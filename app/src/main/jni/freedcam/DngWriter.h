//
// Created by troop on 23.10.2016.
//

#ifndef FREEDCAM_DNGWRITER_H
#define FREEDCAM_DNGWRITER_H


#include "../tiff/libtiff/tiffio.h"
#include "../tiff/libtiff/tiffiop.h"
#include "ExifInfo.h"
#include "GpsInfo.h"
#include "DngProfile.h"
#include "CustomMatrix.h"
#include "OpCode.h"
#include <android/log.h>
#include <../tiff/libtiff/tif_dir.h>
#include <assert.h>
#include <stdlib.h>


#define LOSY_JPEG 34892
#define LINEAR_RAW 34892

//typedef unsigned long long uint64;
class DngWriter
{

private:
    //open tiff from filepath
    TIFF *openfTIFF(char* fileSavePath);
    //open tiff from filedescriptor
    TIFF *openfTIFFFD(char* fileSavePath, int fd);
    void writeIfd0(TIFF *tif);
    void makeGPS_IFD(TIFF *tif);
    void writeExifIfd(TIFF *tif);
    void processTight(TIFF *tif);
    void process10tight(TIFF *tif);
    void process12tight(TIFF *tif);
    void processLoose(TIFF *tif);
    void processSXXX16(TIFF *tif);
    void processSXXX16crop(TIFF *tif);
    void process16to10(TIFF *tif);
    void process16to12(TIFF *tif);
    void writeRawStuff(TIFF *tif);
    void quadBayer16bit(TIFF *tif);
    void process16ToLossless(TIFF *tiff);
    unsigned short getColor(int row, int col);

public:
    ExifInfo *exifInfo;
    GpsInfo *gpsInfo;
    DngProfile * dngProfile;
    CustomMatrix * customMatrix;
    OpCode * opCode = NULL;
    char* _make = NULL;
    char*_model = NULL;
    char* _dateTime = NULL;

    // bytes behind bayerBytes; every unpacker that reads rows checks against it (ST9)
    long rawSize = 0;

    char *fileSavePath = NULL;
    long fileLength;
    unsigned char* bayerBytes = NULL;

    float *tonecurve;
    int tonecurvesize;
    float *huesatmapdata1;
    int huesatmapdata1_size;
    float *huesatmapdata2;
    int huesatmapdata2_size;
    float baselineExposure;
    float baselineExposureOffset;
    unsigned int bayergreensplit;

    int *huesatmapdims;


    int fileDes;
    bool hasFileDes;

    int crop_width;
    int crop_height;
    int compression = COMPRESSION_NONE;

    int thumbheight, thumwidth;
    unsigned char* _thumbData;

    DngWriter()
    {
        exifInfo = NULL;
        gpsInfo = NULL;
        dngProfile = NULL;
        customMatrix = NULL;
        opCode = NULL;
        fileDes = -1;
        hasFileDes = false;
        tonecurve = NULL;
        fileSavePath = NULL;
        fileLength = 0;
        bayerBytes = NULL;
        tonecurvesize = 0;
        huesatmapdata1 = NULL;
        huesatmapdata1_size = 0;
        huesatmapdata2 = NULL;
        huesatmapdata2_size = 0;
        huesatmapdims = NULL;
        crop_width = 0;
        crop_height =0;
        // the raw-to-DNG converter never sets these, so its DNGs carried whatever was in memory (A/B on the 6T, 2026-10-22)
        baselineExposure = 0;
        baselineExposureOffset = 0;
    }

    // false when nothing usable was written: no file, no data, an unpacker refused the input, or a
    // libtiff/lj92 write failed (F2)
    bool WriteDNG();
    void clear();
    // set by an unpacker that refuses its input; WriteDNG then reports the file as not written
    bool rawRefused = false;
    // set when libtiff or lj92 fails to write (disk full, I/O error): the file is truncated
    bool writeFailed = false;


};


#endif //FREEDCAM_DNGWRITER_H
