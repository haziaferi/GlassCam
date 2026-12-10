//
// Created by troop on 25.10.2016.
//

#include <jni.h>
#include <stdlib.h>
#include <algorithm>
#include <cstdint>
#include <new>
#include <vector>
#include <android/log.h>
#include "../tiff/libtiff/tiffio.h"
#include "TiffSetup.h"
#define  LOG_TAG    "freedcam.RawToDngNative"
#define  LOGD(...)  __android_log_print(ANDROID_LOG_DEBUG,LOG_TAG,__VA_ARGS__)

extern "C"
{
    JNIEXPORT void JNICALL Java_glasscam_jni_DngStack_startStack(JNIEnv *env, jobject thiz, jobjectArray filesToStack, jstring outputfile);
}

// Copies a counted float tag; false (and `out` untouched) when the tag is absent or shorter than
// `count`. Until 4.3.105 a missing tag left the previous tag's pointer in place, and nine floats
// were read from AsShotNeutral's three-float buffer.
static bool getFloats(TIFF *tif, ttag_t tag, float *out, int count)
{
    uint16_t n = 0;
    float *p = NULL;
    if (TIFFGetField(tif, tag, &n, &p) != 1 || p == NULL || n < count)
        return false;
    for (int i = 0; i < count; ++i)
        out[i] = p[i];
    return true;
}

// Decodes one strip of 10-bit packed or 16-bit little-endian samples into `frame`, never past its
// end (ST9).
static void decodeStrip(const unsigned char *in, tmsize_t inLen, int bitdeep,
                        std::vector<uint16_t> &frame, size_t &count)
{
    auto put = [&](unsigned int px) {
        if (count < frame.size())
            frame[count++] = (uint16_t)px;
    };
    if (bitdeep == 10) {
        for (tmsize_t i = 0; i + 5 <= inLen; i += 5) {
            put(in[i] << 2 | (in[i + 1] & 0b11000000) >> 6);                 // 11111111 11
            put((in[i + 1] & 0b00111111) << 4 | (in[i + 2] & 0b11110000) >> 4); // 222222 2222
            put((in[i + 2] & 0b00001111) << 6 | (in[i + 3] & 0b11111100) >> 2); // 3333 333333
            put((in[i + 3] & 0b00000011) << 8 | in[i + 4]);                  // 44 44444444
        }
    } else {
        for (tmsize_t i = 0; i + 2 <= inLen; i += 2)
            put(in[i] | in[i + 1] << 8);
    }
}

// Reads every strip of one frame. Until 4.3.105 the strip index was taken for the row index: a
// GlassCam DNG holds one whole-image strip, so each "row" decoded the whole image again and wrote
// (height-1) images past the end of the output buffer. True only when every sample was read: a
// short strip would add zeros to the mean (ST11), so the caller adds only a whole frame.
static bool readFrame(TIFF *tif, int bitdeep, std::vector<uint16_t> &frame)
{
    std::fill(frame.begin(), frame.end(), 0);
    tmsize_t stripSize = TIFFStripSize(tif);
    if (stripSize <= 0)
        return false;
    std::vector<unsigned char> inbuf((size_t)stripSize);
    size_t count = 0;
    tstrip_t strips = TIFFNumberOfStrips(tif);
    for (tstrip_t s = 0; s < strips; s++) {
        tmsize_t n = TIFFReadRawStrip(tif, s, inbuf.data(), stripSize);
        if (n < 0)
            return false;
        decodeStrip(inbuf.data(), n, bitdeep, frame, count);
    }
    return count == frame.size();
}

// ST11: the stacked sample is the mean over the merged frames, so the frames are summed in 32 bits
// and divided once. Until 4.3.108 each frame was averaged with the running result, (px + old) / 2,
// which weighted the last frame half and the first 1/2^(n-1) (audit N7).
static void addFrame(const std::vector<uint16_t> &frame, std::vector<uint32_t> &sum)
{
    for (size_t i = 0; i < sum.size(); ++i)
        sum[i] += frame[i];
}

// A frame the stacker can read: untiled, uncompressed, 10- or 16-bit, of the first frame's size.
static bool frameShape(TIFF *tif, uint32_t &width, uint32_t &height, int &bitdeep)
{
    uint16_t bits = 0, compression = COMPRESSION_NONE;
    if (TIFFIsTiled(tif)
            || TIFFGetField(tif, TIFFTAG_IMAGEWIDTH, &width) != 1
            || TIFFGetField(tif, TIFFTAG_IMAGELENGTH, &height) != 1
            || TIFFGetField(tif, TIFFTAG_BITSPERSAMPLE, &bits) != 1)
        return false;
    TIFFGetField(tif, TIFFTAG_COMPRESSION, &compression);
    if (compression != COMPRESSION_NONE || (bits != 10 && bits != 16) || width == 0 || height == 0)
        return false;
    bitdeep = bits;
    return true;
}

static void stack(const std::vector<const char *> &files, const char *outfile)
{
    if (files.empty() || outfile == NULL)
        return;
    installTiffSetup();
    TIFF *tif = TIFFOpen(files[0], "r");
    if (tif == NULL) {
        LOGD("cannot open %s", files[0]);
        return;
    }
    uint32_t width = 0, height = 0;
    int bitdeep = 0;
    if (!frameShape(tif, width, height, bitdeep)) {
        LOGD("first frame is not a 10/16-bit uncompressed strip DNG");
        TIFFClose(tif);
        return;
    }

    float cmat1[9], cmat2[9], neutMat[3], fmat1[9], fmat2[9];
    bool hasCmat1 = getFloats(tif, TIFFTAG_COLORMATRIX1, cmat1, 9);
    bool hasCmat2 = getFloats(tif, TIFFTAG_COLORMATRIX2, cmat2, 9);
    bool hasNeutral = getFloats(tif, TIFFTAG_ASSHOTNEUTRAL, neutMat, 3);
    bool hasFmat1 = getFloats(tif, TIFFTAG_FORWARDMATRIX1, fmat1, 9);
    bool hasFmat2 = getFloats(tif, TIFFTAG_FORWARDMATRIX2, fmat2, 9);
    double noisemat[6];
    bool hasNoise = false;
    {
        uint16_t n = 0;
        double *p = NULL;
        if (TIFFGetField(tif, TIFFTAG_NOISEPROFILE, &n, &p) == 1 && p != NULL && n >= 6) {
            for (int i = 0; i < 6; ++i) noisemat[i] = p[i];
            hasNoise = true;
        }
    }
    unsigned char cfa[4] = {0, 1, 1, 2};
    {
        uint16_t n = 0;
        unsigned char *p = NULL;
        if (TIFFGetField(tif, TIFFTAG_CFAPATTERN, &n, &p) == 1 && p != NULL && n >= 4)
            for (int i = 0; i < 4; ++i) cfa[i] = p[i];
    }
    uint32_t white = (1u << bitdeep) - 1;
    {
        uint16_t n = 0;
        uint32_t *p = NULL;
        if (TIFFGetField(tif, TIFFTAG_WHITELEVEL, &n, &p) == 1 && p != NULL && n >= 1)
            white = p[0];
    }
    float blacklevel = 0;
    {
        uint16_t n = 0;
        float *p = NULL;
        if (TIFFGetField(tif, TIFFTAG_BLACKLEVEL, &n, &p) == 1 && p != NULL && n >= 1)
            blacklevel = p[0];
    }
    // ST11: the illuminants go with the colour matrices copied above, so they are the first frame's
    // (DngWriter's 21 and 17 when it has none); until 4.3.108 they were written as 17 and 21
    uint16_t illum1 = 21, illum2 = 17;
    {
        uint16_t v = 0;
        if (TIFFGetField(tif, TIFFTAG_CALIBRATIONILLUMINANT1, &v) == 1)
            illum1 = v;
        if (TIFFGetField(tif, TIFFTAG_CALIBRATIONILLUMINANT2, &v) == 1)
            illum2 = v;
    }
    LOGD("stack %ux%u, %i bit, white %u", width, height, bitdeep, white);

    // sized in size_t (width*height*16 overflowed an int above ~134 MP)
    const size_t samples = (size_t)width * height;
    // ST11: about 6 bytes a sample; a phone that cannot hold them skips the stack, not the app
    std::vector<uint16_t> frame;
    std::vector<uint32_t> sum;
    try {
        frame.resize(samples);
        sum.assign(samples, 0);
    } catch (const std::bad_alloc &) {
        LOGD("cannot allocate a %ux%u stack", width, height);
        TIFFClose(tif);
        return;
    }
    bool ok = readFrame(tif, bitdeep, frame);
    TIFFClose(tif);
    if (!ok) {
        LOGD("cannot read %s", files[0]);
        return;
    }
    addFrame(frame, sum);
    uint32_t merged = 1;

    //read left dngs and merge them
    for (size_t i = 1; i < files.size(); ++i) {
        TIFF *next = TIFFOpen(files[i], "r");
        if (next == NULL) {
            LOGD("skip %s: cannot open", files[i]);
            continue;
        }
        uint32_t w = 0, h = 0;
        int bits = 0;
        // the same bit depth too: a 16-bit frame's samples are not on a 10-bit frame's scale
        if (!frameShape(next, w, h, bits) || w != width || h != height || bits != bitdeep) {
            LOGD("skip %s: not the first frame's shape", files[i]);
            TIFFClose(next);
            continue;
        }
        if (readFrame(next, bits, frame)) {
            addFrame(frame, sum);
            merged++;
        } else
            LOGD("skip %s: read failed", files[i]);
        TIFFClose(next);
    }
    std::vector<uint16_t>().swap(frame);  // freed before the output buffer is made

    // 16-bit little-endian samples, 2 bytes each
    const size_t outSize = samples * 2;
    std::vector<unsigned char> rawOutputData;
    try {
        rawOutputData.assign(outSize, 0);
    } catch (const std::bad_alloc &) {
        LOGD("cannot allocate the stacked output");
        return;
    }
    for (size_t i = 0; i < samples; ++i) {
        uint32_t px = (sum[i] + merged / 2) / merged;
        rawOutputData[2 * i] = px & 0xff;
        rawOutputData[2 * i + 1] = (px >> 8) & 0xff;
    }
    LOGD("stacked %u frames", merged);

    //create stacked dng
    tif = TIFFOpen(outfile, "w");
    if (tif == NULL) {
        LOGD("cannot create %s", outfile);
        return;
    }

    TIFFSetField (tif, TIFFTAG_SUBFILETYPE, 0);
    TIFFSetField(tif, TIFFTAG_IMAGEWIDTH, width);
    TIFFSetField(tif, TIFFTAG_IMAGELENGTH, height);
    TIFFSetField(tif, TIFFTAG_BITSPERSAMPLE, 16);
    TIFFSetField(tif, TIFFTAG_PHOTOMETRIC, PHOTOMETRIC_CFA);
    TIFFSetField(tif, TIFFTAG_COMPRESSION, COMPRESSION_NONE);
    TIFFSetField (tif, TIFFTAG_SAMPLESPERPIXEL, 1);
    TIFFSetField(tif, TIFFTAG_PLANARCONFIG, PLANARCONFIG_CONTIG);
    TIFFSetField(tif, TIFFTAG_DNGVERSION, "\001\003\0\0");
    TIFFSetField(tif, TIFFTAG_DNGBACKWARDVERSION, "\001\001\0\0");
    if (hasCmat1)
        TIFFSetField(tif, TIFFTAG_COLORMATRIX1, 9, cmat1);
    if (hasCmat2)
        TIFFSetField(tif, TIFFTAG_COLORMATRIX2, 9, cmat2);
    if (hasNeutral)
        TIFFSetField(tif, TIFFTAG_ASSHOTNEUTRAL, 3, neutMat);
    if (hasFmat1)
        TIFFSetField(tif, TIFFTAG_FORWARDMATRIX1, 9, fmat1);
    if (hasFmat2)
        TIFFSetField(tif, TIFFTAG_FORWARDMATRIX2, 9, fmat2);
    // CameraCalibration1/2 are not written, as in DngWriter (SPEC ST8)
    if (hasNoise)
        TIFFSetField(tif, TIFFTAG_NOISEPROFILE, 6, noisemat);
    TIFFSetField(tif, TIFFTAG_CALIBRATIONILLUMINANT1, illum1);
    TIFFSetField(tif, TIFFTAG_CALIBRATIONILLUMINANT2, illum2);

    TIFFSetField(tif, TIFFTAG_ORIENTATION, ORIENTATION_TOPLEFT);

    TIFFSetField (tif, TIFFTAG_CFAPATTERN, 4, cfa);
    TIFFSetField (tif, TIFFTAG_WHITELEVEL, 1, &white);

    short CFARepeatPatternDim[] = { 2,2 };
    TIFFSetField (tif, TIFFTAG_CFAREPEATPATTERNDIM, CFARepeatPatternDim);
    float blacklevelar[4] = { blacklevel, blacklevel, blacklevel, blacklevel };
    TIFFSetField (tif, TIFFTAG_BLACKLEVEL, 4, blacklevelar);
    TIFFSetField (tif, TIFFTAG_BLACKLEVELREPEATDIM, CFARepeatPatternDim);

    TIFFCheckpointDirectory(tif);
    TIFFWriteRawStrip(tif, 0, rawOutputData.data(), (tmsize_t)outSize);
    TIFFRewriteDirectory(tif);
    TIFFClose(tif);
}

JNIEXPORT void JNICALL Java_glasscam_jni_DngStack_startStack(JNIEnv *env, jobject thiz, jobjectArray filesToStack, jstring outputfile)
{
    if (filesToStack == NULL || outputfile == NULL)
        return;
    jsize stringCount = env->GetArrayLength(filesToStack);
    LOGD("FilesToReadCount: %i", (int)stringCount);
    std::vector<jstring> strings;
    std::vector<const char *> files;
    for (jsize i = 0; i < stringCount; i++) {
        jstring string = (jstring) env->GetObjectArrayElement(filesToStack, i);
        if (string == NULL)
            continue;
        const char *chars = env->GetStringUTFChars(string, NULL);
        if (chars == NULL) {
            env->DeleteLocalRef(string);
            continue;
        }
        strings.push_back(string);
        files.push_back(chars);
    }
    const char *outfile = env->GetStringUTFChars(outputfile, NULL);

    stack(files, outfile);

    if (outfile != NULL)
        env->ReleaseStringUTFChars(outputfile, outfile);
    for (size_t i = 0; i < files.size(); i++) {
        env->ReleaseStringUTFChars(strings[i], files[i]);
        env->DeleteLocalRef(strings[i]);
    }
}
