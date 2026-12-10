"""spec_check.py -- gate SPEC.md against the tree.

    python tools/spec_check.py          -> one line per check, exit 1 on any FAIL
    python tools/spec_check.py -v       -> also print what each check looked at

Three things are enforced, so the spec and the code cannot drift apart silently:
  1. the spec's revision line names the versionName/versionCode that app/build.gradle carries;
  2. every `[S-nn]` tag in SPEC.md has a check here, and every check here has a tag in SPEC.md
     (a claim cannot be marked as checked without a check, and a check cannot outlive its claim);
  3. every check passes against the source.

Adding a decision to the spec: write the row, put `[S-nn]` right after the one clause the check
proves (not at the end of the row - a tag certifies its clause only, and each tag appears once),
add `check_Snn` below with the same tag in its docstring, and prove the check can fail by
planting the defect in a scratch copy (tools/spec_check_mutants.py). Run this before the build
in every round.

Stdlib only; no device needed. Run from anywhere: paths resolve from this file.
"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
J = os.path.join(ROOT, "app", "src", "main", "java")
R = os.path.join(ROOT, "app", "src", "main", "res")
MANIFEST = os.path.join(ROOT, "app", "src", "main", "AndroidManifest.xml")
GRADLE = os.path.join(ROOT, "app", "build.gradle")
SPEC = os.path.join(ROOT, "SPEC.md")
NATIVE = os.path.join(ROOT, "app", "src", "main", "jni", "freedcam")

VERBOSE = "-v" in sys.argv


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def jfiles(name):
    """Every Java file with this basename."""
    return [os.path.join(d, name) for d, _, fs in os.walk(J) if name in fs]


def jfile(name):
    """The one Java file with this basename, or None when there is none. Two files with the same
    basename FAIL instead of reading as absent (fresh-eyes 2026-09-28: a removal check passed on
    None whether the file was gone or duplicated)."""
    hits = jfiles(name)
    need(len(hits) <= 1, f"{len(hits)} files named {name}: " + ", ".join(os.path.relpath(h, ROOT) for h in hits))
    return hits[0] if hits else None


def gone(name):
    """True when no Java file of this basename exists anywhere under the source tree."""
    return not jfiles(name)


def layout(name):
    return os.path.join(R, "layout", name)


def dimen(name):
    m = re.search(r'<dimen name="%s">([^<]+)</dimen>' % re.escape(name), read(os.path.join(R, "values", "dimens.xml")))
    return m.group(1) if m else None


def color(name):
    m = re.search(r'<color name="%s">([^<]+)</color>' % re.escape(name), read(os.path.join(R, "values", "colors.xml")))
    return m.group(1).upper() if m else None


def strings(qualifier=""):
    path = os.path.join(R, "values" + qualifier, "strings.xml")
    return read(path) if os.path.exists(path) else ""


def method_body(src, name):
    """Body of the first Java method called `name` (brace-matched from its signature)."""
    m = re.search(r'\b%s\s*\([^)]*\)\s*(?:throws [^{]+)?\{' % re.escape(name), src)
    if not m:
        return ""
    i, depth = m.end(), 1
    while i < len(src) and depth:
        depth += {"{": 1, "}": -1}.get(src[i], 0)
        i += 1
    return src[m.end():i - 1]


def xml_root(path):
    """Parsed root of one of this repo's own resource files. The input is the tree itself, not
    untrusted data; the gate is stdlib-only by design and expat resolves no external entities."""
    import xml.etree.ElementTree as ET
    return ET.parse(path).getroot()  # nosemgrep: python.lang.security.use-defused-xml-parse.use-defused-xml-parse


ANDROID = "{http://schemas.android.com/apk/res/android}"


def attrs(el):
    return {k.replace(ANDROID, "android:"): v for k, v in el.attrib.items()}


def by_id(root, id_):
    """The element whose android:id is @+id/<id_>, or None."""
    for el in root.iter():
        if el.attrib.get(ANDROID + "id") in (f"@+id/{id_}", f"@id/{id_}"):
            return el
    return None


class Fail(Exception):
    pass


def need(cond, why):
    if not cond:
        raise Fail(why)


# --------------------------------------------------------------------------------------------
# revision

def revision():
    g = read(GRADLE)
    code = int(re.search(r"versionCode (\d+)", g).group(1))
    name = re.search(r"versionName '([^']+)'", g).group(1)
    s = read(SPEC)
    m = re.search(r"\*\*Revision ([\d.]+) \(versionCode (\d+)\)", s)
    need(m, "SPEC.md has no '**Revision X (versionCode N)' line")
    need(m.group(1) == name and int(m.group(2)) == code,
         f"SPEC.md revision {m.group(1)}/{m.group(2)} != build.gradle {name}/{code}")
    return name, code


# --------------------------------------------------------------------------------------------
# checks -- one per [S-nn] tag; the tag is the first token of the docstring

def check_S01():
    """[S-01] manifest: no legacy storage permissions, allowBackup false"""
    # parsed, not substring-matched: a comment mentioning allowBackup="false" used to satisfy it
    root = xml_root(MANIFEST)
    perms = {el.attrib.get(ANDROID + "name", "") for el in root.iter() if el.tag.startswith("uses-permission")}
    need(not any(p.endswith(("WRITE_EXTERNAL_STORAGE", "READ_EXTERNAL_STORAGE")) for p in perms), "legacy storage permission in the manifest")
    app = root.find("application")
    need(app is not None and app.attrib.get(ANDROID + "allowBackup") == "false", "<application> allowBackup is not false")


def check_S02():
    """[S-02] build.gradle: minSdk 30, targetSdk 36, compileSdk 36"""
    g = read(GRADLE)
    for key, val in (("minSdkVersion", "30"), ("targetSdk", "36"), ("compileSdk", "36")):
        need(re.search(r"\b%s %s\b" % (key, val), g), f"{key} is not {val}")


def check_S03():
    """[S-03] versionName = 4.3.<versionCode-200>"""
    name, code = revision()
    need(name == f"4.3.{code - 200}", f"versionName {name} does not follow 4.3.<versionCode-200> for {code}")


def check_S04():
    """[S-04] every capture path writes into the GlassCam/ child of the SAF tree"""
    src = read(jfile("FileListController.java"))
    need("getGlassCamDocumentFolder" in method_body(src, "getNewImgFileHolder"), "getNewImgFileHolder does not use getGlassCamDocumentFolder()")
    body = method_body(src, "getGlassCamDocumentFolder")
    need('"GlassCam"' in body and "findFile" in body and "createDirectory" in body, "getGlassCamDocumentFolder does not find-or-create the child")
    need(re.search(r"\.createFile\([^)]*\)", src) and "getExternalSdDocumentFile(context).createFile" not in src,
         "a capture path still creates files in the tree root")


def check_S05():
    """[S-05] a vanished or revoked SAF tree reads as no folder"""
    body = method_body(read(jfile("FileListController.java")), "getExternalSdDocumentFile")
    # both guards must end in "no folder": a vanished tree returns null, a revoked grant is caught and returns null
    need(re.search(r"!\s*sdDir\.exists\(\)\)\s*return null;", body), "a tree that does not exist does not read as null")
    need(re.search(r"catch\s*\(\s*SecurityException[^)]*\)\s*\{[^}]*return null;", body), "a revoked grant does not read as null")


def check_S06():
    """[S-06] onCaptureSaved is raised from the capture path only"""
    src = read(jfile("FileListController.java"))
    need("void onCaptureSaved(BaseHolder" in src, "NotifyFilesChanged has no onCaptureSaved")
    need("fireCaptureSaved" in method_body(src, "addFromEventFile") and "fireCaptureSaved" in method_body(src, "addFromEventFiles"),
         "addFromEventFile(s) do not raise onCaptureSaved")
    # "only": the private raiser is called from nowhere but those two methods (its own definition aside)
    calls = len(re.findall(r"\bfireCaptureSaved\(", src)) - 1
    inside = method_body(src, "addFromEventFile").count("fireCaptureSaved(") + method_body(src, "addFromEventFiles").count("fireCaptureSaved(")
    need(calls == inside, f"fireCaptureSaved is called {calls} times, {inside} of them from addFromEventFile(s)")


def check_S07():
    """[S-07] shutter column: 56 dp cells, 72 dp shutter"""
    need(dimen("nextgen_cameraui_textswitch") == "56dp", f"cell is {dimen('nextgen_cameraui_textswitch')}")
    need(dimen("nextgen_shutterbutton_size") == "72dp", f"shutter is {dimen('nextgen_shutterbutton_size')}")


def check_S08():
    """[S-08] the gallery cell opens the newest photo full screen (swipe through GlassCam's pictures, Back to the camera) and refreshes on a new capture"""
    path = jfile("NextGenGalleryButton.java")
    need(path, "NextGenGalleryButton.java missing")
    src = read(path)
    # fresh-eyes 2026-09-28: the old check passed on the word "viewer" in the import line
    need(re.search(r"new Intent\([^;]*ActivityGlassCamViewer\.class", src), "the gallery cell does not start ActivityGlassCamViewer")
    need(re.search(r"putExtra\(\s*ActivityGlassCamViewer\.EXTRA_OPEN_NEWEST_PHOTO\s*,\s*true\s*\)", src), "the cell does not ask for the newest photo")
    viewer = read(jfile("ActivityGlassCamViewer.java"))
    # owner, 4.3.97: a sliding list of pictures, not a folder to click
    # the call after the folder loads, not just the method's name (its declaration would match too)
    need(re.search(r"openNewestFolder\(\);\s*showNewestPhoto\(\);", viewer)
         and "slideholder.setVisibility(View.VISIBLE)" in method_body(viewer, "showNewestPhoto"),
         "the viewer no longer opens the newest photo full screen")
    need(re.search(r"VISIBLE && openedOnPhoto\)\s*\{\s*finish\(\)", viewer), "Back from a photo opened by the cell no longer returns to the camera")
    need("refresh()" in method_body(src, "onCaptureSaved") or "refresh()" in method_body(src, "onFilesChanged"),
         "the cell does not refresh when a capture is saved")


def check_S09():
    """[S-09] level bar: 0.5 deg tolerance, 0.2 deg redraw gate, 2 s hide, SENSOR_DELAY_UI"""
    src = read(jfile("LevelBarView.java"))
    need("LEVEL_TOLERANCE = 0.5f" in src and "MIN_CHANGE = 0.2f" in src and "HIDE_AFTER_MS = 2000" in src, "LevelBarView constants changed")
    need("SENSOR_DELAY_UI" in read(jfile("HorizontLineFragment.java")), "level sensor is not SENSOR_DELAY_UI")


def check_S10():
    """[S-10] BACK closes the drawer on both the dispatcher and the key path"""
    src = read(jfile("ActivityGlassCamMain.java"))
    need("OnBackPressedCallback" in src and "closeSettingsIfOpen" in method_body(src, "handleOnBackPressed"), "gesture BACK does not close the drawer")
    need(re.search(r"KEYCODE_BACK && \((?:refuseBackWhileCapturing\(\) \|\| )?closeSettingsIfOpen\(\)", method_body(src, "onKeyUp")),
         "the BACK key path bypasses closeSettingsIfOpen")


def check_S11():
    """[S-11] settings panel is full width and full height"""
    # fresh-eyes 2026-09-28: the old check fell back to the file's first 800 characters when
    # setting_holder was missing, and read the ROOT view's match_parent - it passed with no panel
    root = xml_root(layout("nextgen_setting_fragment.xml"))
    holder = by_id(root, "setting_holder")
    need(holder is not None, "setting_holder missing from nextgen_setting_fragment.xml")
    a = attrs(holder)
    need(a.get("android:layout_width") == "match_parent" and a.get("android:layout_height") == "match_parent",
         f"setting_holder is {a.get('android:layout_width')} x {a.get('android:layout_height')}")
    inside = {el.attrib.get(ANDROID + "id") for el in holder.iter()}
    for id_ in ("settings_search", "settings_sticky_section", "settings_chips_scroll", "setting_fragment_holder"):
        need(f"@+id/{id_}" in inside, f"{id_} is not inside setting_holder")


def check_S12():
    """[S-12] one list (GROUP_ALL), full-span unclickable sections, no tabs"""
    src = read(jfile("NextGenSettingDummyFragment.java"))
    need("GROUP_ALL = -1" in src and "SpanSizeLookup" in src, "GROUP_ALL / SpanSizeLookup missing")
    need(jfile("SettingTabPagerAdapter.java") is None, "SettingTabPagerAdapter.java still exists")
    ad = read(jfile("NextGenSettingItemRecyclerAdapter.java"))
    need("setClickable(false)" in ad, "section rows are clickable")


def check_S13():
    """[S-13] uniform 76 dp rows, compact stepper with 48 dp steps"""
    need(dimen("nextgen_settings_row_min_height") == "76dp", f"row min is {dimen('nextgen_settings_row_min_height')}")
    for lay in ("nextgen_setting_item.xml", "nextgen_setting_boolitem.xml", "settings_expandable_childs_number.xml"):
        need("@dimen/nextgen_settings_row_min_height" in read(layout(lay)), f"{lay} does not use the row minimum")
    st = read(layout("settings_expandable_childs_number.xml"))
    need(st.count('android:layout_width="48dp"') >= 2 and 'android:maxLines="1"' in st, "stepper is not the compact one-line form")


def check_S14():
    """[S-14] jump chips in their own bottom row, 48 dp targets"""
    x = read(layout("nextgen_setting_fragment.xml"))
    lst, chips = x.find('@+id/setting_fragment_holder"'), x.find('@+id/settings_chips_scroll"')
    need(lst >= 0 and chips >= 0, "list or chips row missing")   # find() is -1 when absent: -1 < n passed before
    need(lst < chips, "chips row is not below the list")
    src = read(jfile("NextGenCameraSettingFragment.java"))
    need("InsetDrawable" in src and "setMinHeight((int) (48 * d))" in src and "setMinWidth((int) (48 * d))" in src, "chips are not 48 dp targets")


def check_S15():
    """[S-15] drawer search: strings in EN and IT, filter in the list"""
    for key in ("settings_search_hint", "settings_search_clear", "settings_search_empty"):
        need(f'name="{key}"' in strings(), f"{key} missing (EN)")
        need(f'name="{key}"' in strings("-it"), f"{key} missing (IT)")
    need("void setFilter(String" in read(jfile("NextGenSettingDummyFragment.java")), "setFilter missing")


def check_S16():
    """[S-16] picker title row: 48 dp, not clickable, a11y heading, no click listener"""
    t = read(layout("nextgen_setting_picker_title.xml"))
    need('android:minHeight="48dp"' in t and 'android:clickable="false"' in t and 'android:accessibilityHeading="true"' in t, "picker title row attributes")
    ad = read(jfile("NextGenSettingValuePickerAdapter.java"))
    need(re.search(r"if \(getItemViewType\(position\) != ROW_TITLE\)[^\n]*\n\s*holder\.itemView\.setOnClickListener", ad),
         "the adapter does not skip the title row's listener")


def check_S17():
    """[S-17] no update row, no update URL, checker hard-off"""
    need("CHECKFORUPDATES" not in read(jfile("SettingGroupConfig.java")), "the update row is back in the drawer")
    need("isGithubRelease = false" in read(jfile("ReleaseChecker.java")), "ReleaseChecker is not hard-off")
    # Java AND resources: an update link can live in strings.xml as easily as in code
    for top in (J, R):
        for d, _, fs in os.walk(top):
            # res/raw/supported_devices.xml is upstream's device database: its opcode URLs are parsed and
            # rewritten to the config file but never fetched (SettingsManager.loadOpCodes reads local
            # opc*.bin only; fresh-eyes 2026-09-28), so they are data, not an update link
            if os.path.basename(d) == "raw":
                continue
            for f in fs:
                # a URL only: "Created by KillerInk" headers are the GPL author attribution and stay
                if f.endswith((".java", ".xml")) and re.search(r"https?://[^\s\"'<>]*(github\.com|KillerInk)", read(os.path.join(d, f))):
                    raise Fail(f"a github/KillerInk URL is still in {os.path.relpath(os.path.join(d, f), ROOT)}")


def check_S18():
    """[S-18] app colours: dark ground and lime, not stock indigo/pink"""
    need(color("colorPrimary") == "#FF121212", f"colorPrimary {color('colorPrimary')}")
    need(color("colorAccent") == "#64DD17", f"colorAccent {color('colorAccent')}")
    need(color("manual_button_active") == "#64DD17", "the active lime changed")


def check_S19():
    """[S-19] share activity: registered, configChanges, waits for onCaptureSaved"""
    root = xml_root(MANIFEST)
    acts = {el.attrib.get(ANDROID + "name"): el for el in root.iter("activity")}
    share, main = acts.get("glasscam.cam.ActivityGlassCamShare"), acts.get("glasscam.cam.ActivityGlassCamMain")
    need(share is not None and main is not None, "ActivityGlassCamShare or ActivityGlassCamMain not in the manifest")
    # "the same configChanges as the main activity": compare the attribute itself, not a substring of the tag
    cc = lambda el: set((el.attrib.get(ANDROID + "configChanges") or "").split("|")) - {""}
    need(cc(share) and cc(share) == cc(main), f"share configChanges {sorted(cc(share))} != main {sorted(cc(main))}")
    actions = {a.attrib.get(ANDROID + "name") for a in share.iter("action")}
    need("android.media.action.IMAGE_CAPTURE" in actions, "share activity has no IMAGE_CAPTURE filter")
    need("public void onCaptureSaved(BaseHolder" in read(jfile("ActivityGlassCamShare.java")), "share activity does not listen to onCaptureSaved")


def check_S20():
    """[S-20] the Batch 1 typos stay fixed"""
    s = strings()
    for bad in ("Continouse", "Dectection", "Potrait", "reseted", " wich "):
        need(bad not in s, f"'{bad.strip()}' is back in strings.xml")


def check_S21():
    """[S-21] removed code stays removed: harness, tab adapter, no orphan layout (the count SPEC states), no themesample, no Hilt"""
    for f in ("PresetGridHarnessActivity.java", "PresetGridLayout.java", "SettingTabPagerAdapter.java"):
        need(gone(f), f"{f} is back")
    need("PresetGridHarnessActivity" not in read(MANIFEST), "the harness is in the manifest")
    # the five orphan cameraui_* layouts were never listed by name, so the claim is gated as what it
    # means: no layout is an orphan, and the count SPEC states is the count on disk
    layouts = sorted(f[:-4] for f in os.listdir(os.path.join(R, "layout")) if f.endswith(".xml"))
    stated = re.search(r"\b(\d+) layouts remain\b", read(SPEC))
    need(stated and int(stated.group(1)) == len(layouts), f"SPEC says {stated and stated.group(1)} layouts, the tree has {len(layouts)}")
    corpus = []
    for top in (J, R, MANIFEST):
        for d, _, fs in (os.walk(top) if os.path.isdir(top) else [(os.path.dirname(top), None, [os.path.basename(top)])]):
            corpus += [read(os.path.join(d, f)) for f in fs if f.endswith((".java", ".xml"))]
    text = "\n".join(corpus)
    # R.layout.x, a static-imported layout.x, @layout/x, or the data-binding class XBinding
    orphans = [n for n in layouts if not re.search(r"\blayout\.%s\b|@layout/%s\b|\b%sBinding\b" % (
        n, n, "".join(p.capitalize() for p in n.split("_"))), text)]
    need(not orphans, "orphan layouts: " + ", ".join(orphans))
    need(not any("themesample" in d for d, _, _ in os.walk(J)), "a themesample package is back")
    gradle = [os.path.join(ROOT, p) for p in ("build.gradle", "app/build.gradle", "settings.gradle", "gradle/libs.versions.toml")]
    need(not any("hilt" in read(p).lower() for p in gradle if os.path.exists(p)), "Hilt is back in the build files")


CLICK_CLASSES = ("Button", "ImageButton", "Switch", "SwitchCompat", "CheckBox", "RadioButton", "ToggleButton", "Chip")


def dimen_dp(value):
    """A declared size in dp, following @dimen/ references; None for match_parent/wrap_content/other units."""
    hops = 0
    while value and value.startswith("@dimen/") and hops < 5:
        value, hops = dimen(value[len("@dimen/"):]) or "", hops + 1
    m = re.fullmatch(r"(\d+(?:\.\d+)?)(dp|dip)", (value or "").strip())
    return float(m.group(1)) if m else None


def layout_elements():
    """(layout file, element) for every element of every file in res/layout - no hand-picked list:
    a literal list cannot prove an 'every' claim (fresh-eyes seed, plant G8)."""
    d = os.path.join(R, "layout")
    for f in sorted(os.listdir(d)):
        if f.endswith(".xml"):
            for el in xml_root(os.path.join(d, f)).iter():
                yield f, el


def t7_exceptions():
    """`layout.xml#id` entries that SPEC.md's T7 row names as stated exceptions to the floor."""
    row = next((l for l in read(SPEC).splitlines() if l.startswith("| T7 |")), "")
    return set(re.findall(r"`([\w.]+\.xml#\w+)`", row))


def check_S22():
    """[S-22] no layout declares a tappable view under 48 dp on either side, except the exceptions T7 names"""
    allowed, bad, used = t7_exceptions(), [], set()
    for f, el in layout_elements():
        a = attrs(el)
        tag = el.tag.split(".")[-1]
        if a.get("android:clickable") == "false":
            continue
        if not (a.get("android:clickable") == "true" or "android:onClick" in a or tag.endswith(CLICK_CLASSES)):
            continue
        ident = f"{f}#{a.get('android:id', '?').split('/')[-1]}"
        # per axis: the fixed size if one is declared, else the declared minimum (wrap_content + minHeight)
        w = dimen_dp(a.get("android:layout_width"))
        h = dimen_dp(a.get("android:layout_height"))
        w = w if w is not None else dimen_dp(a.get("android:minWidth"))
        h = h if h is not None else dimen_dp(a.get("android:minHeight"))
        small = [s for s in (w, h) if s is not None and s < 48]
        if small:
            if ident in allowed:
                used.add(ident)
            else:
                bad.append(f"{ident} {w}x{h} dp")
    need(not bad, f"{len(bad)} tappable views declared under 48 dp: " + "; ".join(bad[:8]))
    need(used == allowed, "T7 names exceptions that no longer exist: " + ", ".join(sorted(allowed - used)))


def check_S23():
    """[S-23] every textSize in a layout is sp (directly or through the dimen it names), never dp/dip/px"""
    bad = []
    for f, el in layout_elements():
        ts = el.attrib.get(ANDROID + "textSize")
        if ts is None:
            continue
        v, hops = ts, 0
        while v.startswith("@dimen/") and hops < 5:
            v, hops = dimen(v[len("@dimen/"):]) or "", hops + 1
        if not re.fullmatch(r"\d+(?:\.\d+)?sp", v.strip()):
            bad.append(f"{f}: textSize {ts} = {v}")
    need(not bad, f"{len(bad)} text sizes not in sp: " + "; ".join(bad[:6]))


def check_S24():
    """[S-24] every activity in the manifest is locked to landscape"""
    acts = list(xml_root(MANIFEST).iter("activity"))
    need(acts, "no activities found in the manifest")
    loose = [a.attrib.get(ANDROID + "name", "?").split(".")[-1] for a in acts
             if a.attrib.get(ANDROID + "screenOrientation") not in ("landscape", "sensorLandscape")]
    need(not loose, "not landscape-locked: " + ", ".join(loose))


def check_S25():
    """[S-25] the value scale opens beside the shutter column: anchored to the end, clear of two column cells"""
    root = xml_root(layout("nextgen_cameraui_manual_fragment_rotatingseekbar.xml"))
    frame = by_id(root, "frameLayout")
    need(frame is not None and by_id(frame, "seekbar") is not None, "the value scale's frame or seekbar is missing")
    a = attrs(frame)
    need(a.get("android:layout_alignParentEnd") == "true" or a.get("android:layout_alignParentRight") == "true",
         "the value scale is not anchored to the end (thumb) side")
    need(a.get("android:layout_alignParentStart") != "true" and a.get("android:layout_alignParentLeft") != "true",
         "the value scale is still anchored to the start (left band)")
    margin = dimen_dp(a.get("android:layout_marginEnd") or a.get("android:layout_marginRight"))
    cell = dimen_dp("@dimen/nextgen_cameraui_textswitch")
    need(margin is not None and cell is not None and margin >= 2 * cell,
         f"end margin {margin} dp does not clear the two {cell} dp column cells")


def check_S26():
    """[S-26] no Play button on stills: the button is bound to its model, and the model hides it for JPG, JPS, DNG and raw"""
    x = xml_root(layout("glasscamviewer_screenslide_fragment.xml"))
    play = by_id(x, "button_play")
    need(play is not None, "button_play missing from the viewer")
    # the Batch 2 hide never reached the screen: the model was set, the view was never bound (6T walk 2026-09-28)
    need(play.attrib.get("setVisibility", "").replace(" ", "") == "@{screenslideFragmentModel.playButton.visibility}",
         "button_play is not bound to playButton.visibility")
    src = read(jfile("ScreenSlideFragmentModelView.java"))
    body = method_body(src, "updateUi")
    for ending in ("JPG", "DNG", "RAW"):
        branch = re.search(r"FileEnding\.%s\)[^{]*\{(.*?)\n            \}" % ending, body, re.S)
        need(branch and "playButton.setVisibility(false)" in branch.group(1), f"the {ending} branch does not hide Play")


def check_S27():
    """[S-27] Camera2 mode defaults do not depend on the phone's language: picked by the English label of the mode, every caller passes the array id"""
    src = read(jfile("Camera2Util.java"))
    body = method_body(src, "detectIntMode")
    # the Italian 6T never found "Fast" ("Veloce") and fell through to noise reduction Off (2026-09-28)
    need("getDefaultLocaleStringArray" in body and "defaultLabel(" in body,
         "detectIntMode does not pick its default through the English labels")
    need(not re.search(r'map\.get\("', src), 'Camera2Util looks a mode up by a literal (translated) label again')
    calls = []
    for root, _, files in os.walk(J):
        for f in files:
            if f.endswith(".java"):
                calls += re.findall(r"Camera2Util\.detectIntMode\(([^;]*)\);", read(os.path.join(root, f)), re.S)
    need(len(calls) >= 14, f"only {len(calls)} detectIntMode callers found")
    for c in calls:
        need(re.search(r",\s*R\.array\.\w+\s*,\s*settingsManager\s*$", c),
             f"a detectIntMode caller does not pass an array id: {c[-80:]!r}")


def check_S29():
    """[S-29] one histogram button: the app histogram is added only when the phone has no hardware histogram"""
    src = read(jfile("NextGenCameraUiFragment.java"))
    adds = re.findall(r"if \(([^\n]*)\)\s*\n\s*addUiTextSwitch\(aboveRight, \(BooleanSettingModeInterface\) parameterHandler\.get\(SettingKeys\.HISTOGRAM\)", src)
    need(len(adds) == 1, f"{len(adds)} places add the app histogram button")
    need(re.search(r"HISTOGRAM_STATS_QCOM\)\s*==\s*null", adds[0]),
         "the app histogram button is not conditional on the hardware histogram being absent")


def check_S30():
    """[S-30] flash is set on the Flash toggle only: the AE mode row keeps on/off; red-eye is a Flash state"""
    det = read(jfile("AutoExposureModeDetector.java"))
    body = method_body(det, "findAndFillSettings")
    need("R.string.on" in body and "R.string.off" in body and "setValues" in body,
         "the Auto Exposure Mode row is no longer filtered to on/off")
    # values are stored as "label,mode" pairs: comparing the whole entry to "On" matched nothing, left the
    # row with no values and hid it (4.3.95 walk on the 6T, screenshot 251)
    need(re.search(r"lastIndexOf\(','\)|split\(\",\"\)", body) and re.search(r"label\.equals\(on\)", body),
         "the on/off filter does not compare the label part of the stored 'label,mode' values")
    flash = read(jfile("FlashMode.java"))
    need("font_flash_redeye" in method_body(flash, "setValue"), "FlashMode does not handle the red-eye state")
    need("CONTROL_AE_MODE_ON_AUTO_FLASH_REDEYE" in method_body(flash, "setToRedEye"), "the red-eye state does not set the red-eye AE mode")
    fdet = read(jfile("FlashDetector.java"))
    need("CONTROL_AE_MODE_ON_AUTO_FLASH_REDEYE" in fdet and "font_flash_redeye" in fdet,
         "the Flash toggle no longer offers red-eye where the camera supports it")
    glyphs = read(os.path.join(R, "values", "fontglyphs.xml"))
    # E021 is the "A" + bolt glyph, E018 the plain bolt (rendered from res/font/glasscam.ttf, 2026-10-21)
    need(re.search(r'name="font_flash_auto"[^>]*>\\uE021<', glyphs) and re.search(r'name="font_flash_always"[^>]*>\\uE018<', glyphs),
         "the auto and always flash icons are swapped again (auto must be the A + bolt glyph, U+E021)")
    sw = read(jfile("NextGenCameraUiTextSwitch.java"))
    need(re.search(r'case "red-eye":\s*return c\.getString\(R\.string\.font_flash_redeye\)', sw),
         "Camera1's red-eye word is not mapped to the red-eye glyph")


def check_S31():
    """[S-31] the camera key takes the picture on press (it never did until 4.3.95)"""
    src = read(jfile("KeyPressedController.java"))
    first = re.search(r"if \(keyCode != activeKeyEvent\) \{(.*?)return true;", method_body(src, "onKeyDown"), re.S)
    need(first and "KEYCODE_CAMERA" in first.group(1) and "startWork(" in first.group(1),
         "a first camera-key press does not call startWork")
    need('"Start Work"' not in src, "the key message is hard-coded again (T8)")


def check_S32():
    """[S-32] one row per job: one MFNR row, one save-camera-info row, no rows that can never show"""
    cfg = read(jfile("SettingGroupConfig.java"))
    for gone_row in ("SettingKeys.XIAOMI_MFNR", "setting_savecamparams_header", "setting_dump_vendor_keys_header",
                     "SettingKeys.SECONDARY_SENSOR_SIZE", "SettingKeys.SCENE_DETECT", "SettingKeys.COLOR_CORRECTION_MODE"):
        need(gone_row not in cfg, f"{gone_row} is a settings row again")
    need(cfg.count("setting_savecaminfo_header") == 1, "not exactly one Save camera info row")
    need(cfg.count("SettingKeys.MFNR,") == 1, "not exactly one MFNR row")
    ph = read(jfile("ParameterHandlerApi2.java"))
    need(re.search(r"SettingKeys\.MFNR\)\.isSupported\(\)\s*\?\s*SettingKeys\.XIAOMI_MFNR\s*:\s*SettingKeys\.MFNR,\s*new XiaomiMfnr", ph),
         "Xiaomi's MFNR no longer stands in for the MFNR row")


def check_S33():
    """[S-33] captures are stored with a concrete MIME type: no wildcard reaches MediaStore or a SAF createFile; raw dumps go to Documents/GlassCam"""
    msc = read(jfile("MediaStoreController.java"))
    flc = read(jfile("FileListController.java"))
    # Android 14 rejects "image/*" ("Unsupported MIME type"): every capture crashed on the 9 Pro (walk 2026-10-21)
    for name, src in (("MediaStoreController", msc), ("FileListController", flc)):
        hits = re.findall(r'(?:MIME_TYPE\s*,|createFile\()\s*"[^"]*\*"', src)
        need(not hits, f"{name} sends a wildcard MIME type again: {hits[0] if hits else ''}")
    body = method_body(msc, "mimeFor")
    need('"image/jpeg"' in body and '"image/x-adobe-dng"' in body and '"video/mp4"' in body, "mimeFor no longer maps jpg/dng/mp4")
    need(re.search(r'DUMPS_PATH\s*=\s*"Documents/GlassCam/"', msc), "raw dumps no longer go to Documents/GlassCam")
    need("MediaStore.Files.getContentUri" in method_body(msc, "addImg"), "raw dumps are not inserted through the Files collection")
    need("getDumps(" in method_body(msc, "getFilesFromFolder"), "the gallery no longer lists the raw dumps")


def check_S28():
    """[S-28] noise reduction Off never reaches the Camera2 preview request: every preview write goes through previewValue, which maps Off to Fast"""
    src = read(jfile("CaptureSessionHandler.java"))
    # an Off preview keeps delivering frames on the 6T but shows a frozen, smeared image (owner, 2026-09-28)
    raw = re.findall(r"mPreviewRequestBuilder\.set\(key\s*,\s*value\)", src)
    need(not raw, f"{len(raw)} preview write(s) bypass previewValue")
    body = method_body(src, "previewValue")
    need("NOISE_REDUCTION_MODE_OFF" in body and "NOISE_REDUCTION_MODE_FAST" in body,
         "previewValue no longer maps noise reduction Off to Fast")


def check_S34():
    """[S-34] a DNG preview's decoded image is freed with LibRaw's dcraw_clear_mem, never delete, and the file buffer LibRaw reads from is freed only in recycle()"""
    src = read(os.path.join(NATIVE, "LibRawWrapper.cpp"))
    # CodeQL cpp/new-free-mismatch, 2026-10-22: dcraw_make_mem_image mallocs; the gallery's DNG thumbnails ran `delete image`
    body = method_body(src, "LibRawWrapper::getBitmap")
    need("dcraw_clear_mem(image)" in body, "getBitmap no longer frees the image with dcraw_clear_mem")
    need(not re.search(r"\bdelete\s+image\b", src), "the malloc'd image is deleted again")
    need(re.search(r"image\s*==\s*NULL", body), "getBitmap uses the image without a null check")
    need("free(buffer)" not in body, "getBitmap frees the buffer LibRaw still points into")
    need("free(buffer)" in method_body(src, "LibRawWrapper::recycle"), "recycle() no longer frees the file buffer")


def check_S35():
    """[S-35] no value list advances an int counter by a float step, and the exposure-compensation list counts whole tenths"""
    # CodeQL java/implicit-cast-in-compound-assignment, 2026-10-22: `i += step` truncates each add, so a step below 1 never ended
    # an int `step` read from a device XML defaults to 0 (getIntValue(0)), the same endless loop
    bad, seen = [], 0
    for d, _, fs in os.walk(J):
        for f in fs:
            if not f.endswith(".java"):
                continue
            src = read(os.path.join(d, f))
            for sig in re.finditer(r"\b(\w+)\s*\(([^)]*\b(float|int)\s+step\b[^)]*)\)\s*\{", src):
                body = method_body(src[sig.start():], sig.group(1))
                if not re.search(r"for\s*\(\s*int\s+(\w+)\s*=[^;]*;[^;]*;\s*\1\s*\+=\s*(?:int)?[sS]tep\s*\)", body):
                    continue
                seen += 1
                ok = (re.search(r"\+=\s*intStep\s*\)", body) and "Math.max(1, Math.round(step))" in body) if sig.group(3) == "float" \
                    else re.search(r"if\s*\(\s*step\s*<\s*1\s*\)\s*step\s*=\s*1;", body)
                if not ok:
                    bad.append(f"{f}:{sig.group(1)}")
    need(seen >= 9, f"only {seen} step loops found; the scan no longer sees them")
    need(not bad, "a step loop can stall again (float step not rounded, or int step not guarded): " + ", ".join(bad))
    ae = read(jfile("GlassCamAeManger.java"))
    need(not re.search(r"for\s*\(\s*float\s+\w+\s*=", ae), "the EV list accumulates a float again (it ended at 4.999995, centre -0.0)")
    need(re.search(r"for\s*\(\s*int\s+tenths\s*=\s*-50;\s*tenths\s*<=\s*50;", ae), "the EV list no longer runs -5.0 to +5.0 in whole tenths")


def check_S36():
    """[S-36] a raw file LibRaw could not decode is tried once per process, not on every grid bind"""
    src = read(jfile("BitmapHelper.java"))
    # 6T walk 2026-10-22: each 20 MB .bayer was read again on every bind, on up to 8 loader threads
    body = method_body(src, "createCacheImage")
    need(re.search(r"Set<String>\s+undecodableRaws\s*=\s*ConcurrentHashMap\.newKeySet\(\)", src), "the set of undecodable raws is gone")
    need(re.search(r"if\s*\(\s*undecodableRaws\.contains\(file\.getName\(\)\)\s*\)\s*return null;", body), "a refused raw is decoded again on every bind")
    need(re.search(r"if\s*\(\s*response\s*==\s*null\s*\)\s*undecodableRaws\.add\(file\.getName\(\)\)", body), "a refused raw is no longer remembered")


def check_S37():
    """[S-37] DNG buffer and strip sizes are computed in a wide type, never as an int product"""
    # CodeQL cpp/integer-multiplication-cast-to-long, 2026-10-22; the stacker's width*height*16 overflowed above ~134 MP
    bad = []
    for name in ("DngWriter.cpp", "DngStacker.cpp"):
        src = re.sub(r"//[^\n]*", "", read(os.path.join(NATIVE, name)))  # commented-out calls do not size anything
        for m in re.finditer(r"TIFFWriteRawStrip\([^;]*\);|new unsigned char\[[^\]]*\]|long finalsize\s*=[^;]*;", src):
            expr = m.group(0)
            if "*" in expr and not re.search(r"\((?:tmsize_t|size_t|long)\)", expr):
                bad.append(f"{name}: {expr}")
    need(not bad, "an int product sizes a DNG buffer again: " + "; ".join(bad))


def check_S38():
    """[S-38] the vendored LibRaw and libtiff are their release tarballs as tools/vendor_libs.py imported them: no file changed, missing or added (VENDORED.json)"""
    sys.path.insert(0, os.path.join(ROOT, "tools"))
    import vendor_libs
    problems = vendor_libs.verify()
    need(not problems, "; ".join(problems[:3]) + (f" (+{len(problems) - 3} more)" if len(problems) > 3 else ""))
    entries = json.loads(read(os.path.join(ROOT, "app", "src", "main", "jni", "VENDORED.json")))
    need(entries["libtiff"]["version"] == "4.7.2" and entries["libraw"]["version"] == "0.22.2",
         "the vendored versions no longer match SPEC ST8")
    # SPEC ST8 names each patch; a new one is a SPEC change too
    need([p["file"] for p in entries["libtiff"]["patches"]] == ["libtiff/tif_dir.c", "libtiff/tif_dir.c"]
         and [p["file"] for p in entries["libraw"]["patches"]] == ["src/decompressors/losslessjpeg.cpp"],
         "the vendored libraries' patches no longer match SPEC ST8")


def check_S39():
    """[S-39] every tag the DNG code writes is known to libtiff 4.7.2 or registered by TiffSetup.h, is called the way its definition expects, and CameraCalibration/ActiveArea are not written"""
    # TIFFSetField is variadic: a count where libtiff reads a pointer, or floats where it copies doubles, compiles
    # cleanly and writes a broken DNG (or crashes). Audited tag by tag for the 4.0.9 -> 4.7.2 upgrade (2026-10-22).
    srcs = {n: re.sub(r"//[^\n]*|/\*.*?\*/", "", read(os.path.join(NATIVE, n)), flags=re.S) for n in ("DngWriter.cpp", "DngStacker.cpp")}
    for name, src in srcs.items():
        sets = re.findall(r"TIFFSetField\s*\(([^;]*)\);", src)
        cfa = [s for s in sets if "TIFFTAG_CFAPATTERN" in s]
        need(cfa and all(re.search(r"TIFFTAG_CFAPATTERN\s*,\s*4\s*,", s) for s in cfa), f"{name}: CFAPattern is set without its count")
        bad = [s for s in sets if re.search(r"TIFFTAG_(CAMERACALIBRATION[12]|ACTIVEAREA)\b", s)]
        need(not bad, f"{name}: writes {bad[0].split(',')[1].strip() if bad else ''} (SPEC ST8: not written until decided)")
        need(not re.search(r"TIFFTAG_(OPC[23]|FOWARDMATRIX[12]|EP_STANDARD_ID)\b|GPSTAG_GPS", src), f"{name}: a tag name from FreeDcam's patched libtiff is back")
    # A/B on the 6T, 2026-10-22: libtiff 4.7.2 compiles its DNG 1.2/1.3 tags and TIFF/EP StandardID out with #if 0,
    # so ForwardMatrix, NoiseProfile and StandardID were silently dropped ("Unknown tag"). Every tag the DNG code
    # sets must be active in the vendored libtiff (preprocessor applied) or registered by TiffSetup.h - not both.
    dirinfo = read(os.path.join(ROOT, "app", "src", "main", "jni", "tiff", "libtiff", "tif_dirinfo.c"))
    active_src, depth = [], 0
    for line in dirinfo.splitlines():
        s = line.strip()
        if depth:
            depth += 1 if re.match(r"#\s*if", s) else -1 if re.match(r"#\s*endif", s) else 0
        elif re.match(r"#\s*if\s+0\b", s):
            depth = 1
        else:
            active_src.append(line)
    active = set(re.findall(r"\{\s*((?:TIFFTAG|EXIFTAG|GPSTAG)_\w+)\s*,", "\n".join(active_src)))
    setup = read(os.path.join(NATIVE, "TiffSetup.h"))
    registered = set(re.findall(r"\{\s*(TIFFTAG_\w+)\s*,", setup))
    used = set()
    for src in srcs.values():
        used |= set(re.findall(r"TIFFSetField\s*\(\s*\w+\s*,\s*((?:TIFFTAG|EXIFTAG|GPSTAG)_\w+)", src))
    # compared by tag number: TIFFTAG_CFAPATTERN is libtiff's alias of TIFFTAG_EP_CFAPATTERN (33422)
    tiffh = read(os.path.join(ROOT, "app", "src", "main", "jni", "tiff", "libtiff", "tiff.h"))
    num = {n: int(v) for n, v in re.findall(r"#define\s+((?:TIFFTAG|EXIFTAG|GPSTAG)_\w+)\s+(\d+)\b", tiffh)}
    need(all(t in num for t in used | registered), "a tag the DNG code uses is not defined in tiff.h: "
         + ", ".join(sorted(t for t in used | registered if t not in num)))
    active_n, registered_n = {num[t] for t in active if t in num}, {num[t] for t in registered}
    unknown = sorted(t for t in used if num.get(t) not in active_n and num.get(t) not in registered_n)
    need(not unknown, "libtiff does not know these tags and TiffSetup.h does not register them (they would be dropped): " + ", ".join(unknown))
    twice = sorted(t for t in registered if num[t] in active_n)
    need(not twice, "TiffSetup.h registers tags libtiff already defines: " + ", ".join(twice))
    for name, src in srcs.items():
        opens = [m.start() for m in re.finditer(r"TIFF(?:Fd)?Open\s*\(", src)]
        need(opens and "installTiffSetup()" in src, f"{name}: opens TIFFs without installTiffSetup()")
    w = srcs["DngWriter.cpp"]
    need(re.search(r"TIFFTAG_PROFILEHUESATMAPDIMS\s*,\s*3\s*,\s*huesatmapdims\s*\)", w), "ProfileHueSatMapDims lost its count (TiffSetup.h registers it with passcount 1)")
    for tag, arr in (("GPSTAG_LONGITUDE", "longitude"), ("GPSTAG_LATITUDE", "latitude"), ("GPSTAG_TIMESTAMP", "gpsTime")):
        need(re.search(r"double %s\[3\]" % arr, w) and re.search(r"%s\s*,\s*%s\s*\)" % (tag, arr), w),
             f"{tag} is not passed as an array of 3 doubles")
    need(re.search(r"TIFFTAG_XRESOLUTION\s*,\s*7200\.0\s*\)", w) and re.search(r"TIFFTAG_YRESOLUTION\s*,\s*7200\.0\s*\)", w),
         "X/YResolution are passed as ints again (libtiff reads a double)")
    ctor = method_body(read(os.path.join(NATIVE, "DngWriter.h")), "DngWriter")
    need(re.search(r"baselineExposure\s*=\s*0;", ctor) and re.search(r"baselineExposureOffset\s*=\s*0;", ctor),
         "BaselineExposure/Offset start uninitialized again (the converter wrote whatever was in memory)")


def check_S40():
    """[S-40] the raw-to-DNG converter scrolls, so its Save profile and Convert buttons can be reached in landscape"""
    # 6T walk 2026-10-22: the form left both buttons 0 px tall, so the converter could not convert anything
    root = xml_root(layout("dngconvertingfragment.xml"))
    A = "{http://schemas.android.com/apk/res/android}"
    scrolls = [e for e in root.iter() if e.tag == "ScrollView"]
    need(scrolls, "the converter has no ScrollView")
    inside = {e.get(A + "id") for s in scrolls for e in s.iter()}
    for bid in ("@+id/button_convertDng", "@+id/button_saveProfile"):
        need(bid in inside, f"{bid} is outside the scrolling area")


def check_S41():
    """[S-41] the converter resolves a content:// file through the gallery's own list (MediaStore items and SAF documents), never as a SAF tree"""
    # 6T walk 2026-10-22: the raw dumps are MediaStore items since 4.3.96; DocumentFile.fromTreeUri threw on them
    src = read(jfile("DngConvertingFragment.java"))
    need("fromTreeUri(" not in src, "a file URI is read as a SAF tree again")
    body = method_body(src, "doInBackground")
    need(re.search(r"startsWith\(\"content\"\)", body) and "holderUri(b)" in body, "content:// files are no longer matched against the gallery's list")
    need("convertFiles.isEmpty()" in body, "an unresolved file crashes the converter again (get(0) on an empty list)")
    # a second conversion of the same raw appended to the old DNG (doubled the file) while its output opened "rw"
    # (4.3.106: a read-only "r" open sizes the input; only the opens that write are the output)
    opens = [m for m in re.findall(r"openFileDescriptor\([^;]*?\"(\w+)\"\)", src) if "w" in m]
    need(opens and all(m == "rwt" for m in opens), f"the converter opens its output without truncating it: {opens}")


def check_S42():
    """[S-42] a full manual exposure stays manual: no flash state, restored or chosen, switches AE back on"""
    # 6T bench 2026-10-22: flash "off", restored after the manual ISO and shutter, set CONTROL_AE_MODE_ON,
    # so every photo was auto-exposed (1/92-1/30-1/48 s at a set 1/30 s)
    flash = read(jfile("FlashMode.java"))
    need(re.search(r"getActiveAeState\(\)\s*==\s*AeStates\.manual", flash), "FlashMode no longer reads the AE manager's state")
    body = method_body(flash, "setValue")
    guard = re.search(r"if \(isManualExposure\(\)\)\s*\{(.*?)\}\s*else if", body, re.S)
    need(guard, "FlashMode.setValue sets the AE mode without checking for a manual exposure")
    need("CONTROL_AE_MODE" not in guard.group(1) and "FLASH_MODE_OFF" in guard.group(1),
         "under a manual exposure FlashMode touches the AE mode or arms the flash")
    qcom = read(jfile("AeManagerCamera2Qcom.java"))
    manual = qcom.split("case manual:", 1)[1].split("case iso_priority:", 1)[0]
    need("CaptureRequest.FLASH_MODE_OFF" in manual, "Qualcomm's manual mode leaves the flash armed")
    auto = qcom.split("default:", 1)[1].split("break;", 1)[0]
    # since 4.3.108 auto and both priority modes share autoExposureOn (C25, S-69)
    on = method_body(qcom, "autoExposureOn")
    need("autoExposureOn();" in auto and "get(SettingKeys.FLASH_MODE)" in on and "setStringValue" in on,
         "leaving manual on Qualcomm no longer puts the user's flash choice back")


def check_S43():
    """[S-43] BACK during a recording, interval or bracket only shows a toast; at rest it exits"""
    src = read(jfile("ActivityGlassCamMain.java"))
    gesture = method_body(src, "handleOnBackPressed")
    need("refuseBackWhileCapturing()" in gesture and gesture.index("refuseBackWhileCapturing()") < gesture.index("closeSettingsIfOpen()"),
         "gesture BACK does not check for a running capture first")
    key = method_body(src, "onKeyUp")
    need(re.search(r"KEYCODE_BACK && \(refuseBackWhileCapturing\(\) \|\|", key), "the BACK key does not check for a running capture first")
    refuse = method_body(src, "refuseBackWhileCapturing")
    need("isCaptureRunning()" in refuse and "R.string.stop_recording_first" in refuse and ".show()" in refuse,
         "refuseBackWhileCapturing does not ask the module, or does not toast")
    need("stopRecordingToast.cancel()" in refuse, "repeated BACK presses queue one toast each")
    need(re.search(r"default boolean isCaptureRunning\(\)\s*\{\s*return false;", read(jfile("ModuleInterface.java"))),
         "ModuleInterface has no isCaptureRunning default")
    # each module answers from the state that lasts the whole capture (IsWorking drops between frames)
    for name, state in (("VideoModuleApi2.java", "return isRecording;"),
                        ("AbstractVideoModule.java", "return isWorking;"),
                        ("IntervalApi2.java", "intervalHandler.IsWorking()"),
                        ("IntervalModuleCamera1.java", "intervalHandler.IsWorking()"),
                        ("PictureModuleApi2.java", "return seriesRunning;"),
                        ("BracketModule.java", "return waitForPicture;")):
        need(state in method_body(read(jfile(name)), "isCaptureRunning"), f"{name}: isCaptureRunning does not read {state}")
    pic = read(jfile("PictureModuleApi2.java"))
    need("seriesRunning = isBurstCapture;" in method_body(pic, "takePicture"), "a burst/bracket series is not marked running")
    need("seriesRunning = false;" in method_body(pic, "onSesssionRdy"), "a finished series stays marked running")
    need("waitForPicture = false;" in method_body(read(jfile("PictureModule.java")), "InitModule"),
         "Camera1: a bracket frame that came back empty keeps BACK refused until the app restarts")
    for d in ("values", "values-it"):
        need('name="stop_recording_first"' in read(os.path.join(R, d, "strings.xml")), f"{d}: stop_recording_first missing")


def check_S44():
    """[S-44] the normal preview's transform is sized from the preview view, not the screen"""
    # critique 2026-11-21: the screen size (2412 px) for a 2316 px view squeezed the 9 Pro's frame 4 %
    src = read(jfile("NormalPreview.java"))
    rot = method_body(src, "setRotation")
    need("applyTransform(" in rot, "setRotation no longer goes through applyTransform")
    # review 2026-11-21: a transform computed once went stale when the view resized (system bars)
    ctor = method_body(src, "NormalPreview")
    need("addOnLayoutChangeListener" in ctor and "applyTransform(frameW, frameH, frameRotation)" in ctor,
         "a resized preview view keeps the transform of its old size")
    body = method_body(src, "applyTransform")
    need("view.getWidth() > 0 ? view.getWidth()" in body and "view.getHeight() > 0 ? view.getHeight()" in body,
         "the transform does not read the preview view's own size")
    call = re.search(r"MatrixUtil\.getTransFormMatrix\(([^;]*)\);", body)
    need(call and "displaySize" not in call.group(1), "the transform is given the screen size directly")


def check_S45():
    """[S-45] dropping the active strip button removes its observer, in one place, on every path"""
    # critique 2026-11-21: a closed scale came back after a module pick with no strip item lit
    src = read(jfile("NextGenManualsFragment.java"))
    det = method_body(src, "detachCurrentButton")
    need("removeOnPropertyChangedCallback(selectedParameterObserver)" in det and "currentButton = null" in det
         and "seekbar.setVisibility(View.GONE)" in det, "detachCurrentButton does not hide, unlight and unobserve")
    need(src.count("currentButton = null") == 1, "currentButton is cleared outside detachCurrentButton")
    click = src.split("manualButtonClickListner = new", 1)[1].split("//####", 1)[0]
    second_tap = click.split("seekbar.getVisibility() == View.VISIBLE)", 1)[1].split("else", 1)[0]
    need("detachCurrentButton()" in second_tap, "the second tap hides the scale without detaching the button")
    # call sites only (the declaration does not count): the reset, the second tap, the no-values path
    need(len(re.findall(r"\bdetachCurrentButton\(\);", src)) >= 4, "a reset, no-values or destroy path does not detach the button")
    # review 2026-11-21: a destroyed view left its observer on the parameter, posting to a gone seekbar
    need("detachCurrentButton();" in method_body(src, "onDestroyView"), "a destroyed strip keeps its button's observer")
    states = method_body(src, "onViewStateChanged")
    need("seekbar.post(this::detachCurrentButton)" in states, "a hidden parameter does not detach the button")
    # review 2026-11-21: an Enabled event queued before a detach re-showed the scale with nothing lit
    enabled = states.split("case Enabled:", 1)[-1]
    need("if (currentButton != null)" in enabled, "an Enabled event shows the scale with no button active")


def check_S46():
    """[S-46] the manual strip's glyph and value keep their 100 % size at any system text size"""
    # owner 4.3.103 / critique 2026-11-21: at 200 % the fixed value boxes cut "(A)6400" to "(A)…"
    bind = method_body(read(jfile("NextGenManualButton.java")), "bind")
    need("textViewHeader.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22f)" in bind,
         "the strip glyph scales with the system text size")
    need("textViewValue.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9f)" in bind,
         "the strip value scales with the system text size")
    lay = read(layout("nextgen_manual_button.xml"))
    need('android:textSize="22sp"' in lay and 'android:textSize="9sp"' in lay,
         "the layout's 22sp / 9sp no longer match the capped sizes")


def check_S47():
    """[S-47] strip and column backgrounds at #B3000000 at least; drawer secondary text #CCFFFFFF"""
    # owner / critique 2026-11-21: on #66000000 a white scene pulled the strip's values to 2.85:1 (lime 1.61:1)
    need(color("nextgen_control_scrim") == "#B3000000", "nextgen_control_scrim is not #B3000000")
    strip = read(os.path.join(R, "drawable", "halfroundtopcorners.xml"))
    need("#66000000" not in strip and strip.count("@color/nextgen_control_scrim") == 2,
         "the strip background is not the control scrim")
    frag = xml_root(layout("nextgen_cameraui_fragment.xml"))
    for hid in ("right_top_holder", "linearlayout_previewpostprocessingmodes", "right_ui_items_bottom", "left_ui_holder"):
        el = by_id(frag, hid)
        need(el is not None and attrs(el).get("android:background") == "@color/nextgen_control_scrim",
             f"column holder {hid} is not on the control scrim")
    need(color("nextgen_menu_secondary_text") == "#CCFFFFFF", "the drawer's secondary text is not #CCFFFFFF")


def check_S48():
    """[S-48] elapsed capture time shows in the info pill (m:ss, after 1 s), not on the shutter"""
    # owner 4.3.103 / critique 2026-11-21: #00FF00 on a grey band across the stop button measured 2.80:1
    sah = read(jfile("ShutterAnimationHandler.java"))
    need("drawText(" not in sah and "Color.GREEN" not in sah, "the shutter still draws a timer")
    sb = read(jfile("ShutterButton.java"))
    need("drawTimer(" not in sb, "ShutterButton still switches a shutter timer")
    # review 2026-11-21: the self-timer states stayed inside the shutter, so the pill never counted them
    need("cameraApiManager.fireCaptureState(CaptureStates.selftimerstart)" in sb
         and "cameraApiManager.fireCaptureState(CaptureStates.selftimerstop)" in sb,
         "the self-timer's states do not reach the other capture-state listeners")
    iov = read(jfile("InfoOverlayModelView.java"))
    cap = method_body(iov, "onCaptureStateChanged")
    for st in ("video_recording_start", "image_capture_start", "continouse_capture_work_start", "selftimerstart"):
        need(st in cap, f"the pill does not count from {st}")
    runner = iov.split("private final Runnable runner", 1)[-1]
    need("elapsed(" in runner and ">= 1000" in runner, "the pill's clock does not switch to the elapsed time after 1 s")
    el = method_body(iov, "elapsed")
    need("%d:%02d" in el and "SSS" not in el, "the elapsed time is not m:ss")
    # review 2026-11-21: a stop event lost while paused left an old count on screen after a resume
    start = method_body(iov, "start")
    need("countingSince = 0;" in start and "recording = false;" in start
         and start.index("countingSince = 0;") < start.index("addCaptureStateChangedEventListner"),
         "a resume does not start the pill's count from nothing")


def check_S49():
    """[S-49] the picker's selected value carries a check mark and the selected state, not lime alone"""
    # owner 4.3.103 / critique 2026-11-21: lime vs white is 1.77:1, colour as the only cue
    bind = method_body(read(jfile("NextGenSettingValuePickerAdapter.java")), "onBindViewHolder")
    need("R.string.picker_selected_mark" in bind, "the selected value has no check mark")
    need("setSelected(position == selected)" in bind, "the selected value does not set the view's selected state")
    # review 2026-11-21: TalkBack read the mark as well as "selected"; an unmatched value marked row 2
    need("holder.itemView.setContentDescription(label)" in bind, "TalkBack reads the check mark as part of the value")
    dummy = read(jfile("NextGenSettingDummyFragment.java"))
    need("int selected = -1;" in dummy and "scrollToPosition(selected >= 0 ? selected : 0)" in dummy,
         "a stored value that is not offered still marks a row")
    need(re.search(r'<string name="picker_selected_mark" translatable="false">"✓ "</string>', strings()),
         "picker_selected_mark is not the untranslated \"✓ \"")


def check_S50():
    """[S-50] no Italian string is empty (an empty translation hides the English)"""
    # critique 2026-11-21: empty blacklevel / customrowsize left two converter fields unlabelled
    root = xml_root(os.path.join(R, "values-it", "strings.xml"))
    empty = [el.get("name") for el in root.iter("string") if not "".join(el.itertext()).strip()]
    need(not empty, f"empty Italian strings: {', '.join(empty)}")


def check_S51():
    """[S-51] every Spinner in a layout declares a 48 dp minimum height"""
    # critique 2026-11-21: the converter's wrap_content spinners measured 23 dp
    short = []
    for name in sorted(os.listdir(os.path.join(R, "layout"))):
        if not name.endswith(".xml"):
            continue
        for el in xml_root(layout(name)).iter("Spinner"):
            h = attrs(el).get("android:minHeight", "")
            m = re.fullmatch(r"(\d+)dp", h)
            if not (m and int(m.group(1)) >= 48):
                short.append(f"{name}:{attrs(el).get('android:id', '?')}")
    need(not short, f"Spinners without a 48 dp minHeight: {', '.join(short)}")


def check_S52():
    """[S-52] the shutter's animation loop paces every frame from that frame's own start"""
    # 6T walk 2026-11-21: the pause was measured from the loop's start, so after the first frame it
    # never slept; with the timer text gone the loop flooded the main thread for a whole recording
    run = method_body(read(jfile("ShutterAnimationHandler.java")), "run")
    loop = run.split("while (shutteractive)", 1)
    need(len(loop) == 2, "the shutter's animation loop is not where S-52 looks for it")
    body = loop[1]
    need("calcstartTime = System.nanoTime();" in body
         and body.index("calcstartTime = System.nanoTime();") < body.index("Thread.sleep("),
         "the animation loop does not restart its frame clock on every frame")


def check_S53():
    """[S-53] geotags follow the stored Location setting: the row reads it, Off stops the listener, a Camera2 still sets or clears JPEG_GPS_LOCATION every time"""
    # audit 2026-12-07: getStringValue answered "On" for any parameter built with a camera, so
    # stills were geotagged with the setting off; a null fix left the request's old GPS key in place
    gps = read(jfile("GpsParameter.java"))
    need("getGlobal(SettingKeys.LOCATION_MODE).get()" in method_body(gps, "getStringValue"),
         "the Location row no longer reads the stored setting")
    off = method_body(gps, "set").split("else", 1)
    need(len(off) == 2 and "stopLocationListining()" in off[1], "turning Location off no longer stops the listener")
    # review of #6: pausing stopped the listener and nothing restarted it
    loc = re.sub(r"/\*.*?\*/", "", read(jfile("LocationManager.java")), flags=re.S)
    need(re.search(r"@OnLifecycleEvent\(Lifecycle\.Event\.ON_RESUME\)\s*public void onResume\(\)\s*\{\s*startListing\(\);", loc),
         "resuming no longer restarts the location listener (stills lose their geotag after a pause)")
    shot = method_body(read(jfile("PictureModuleApi2.java")), "captureStillPicture")
    need("getGlobal(SettingKeys.LOCATION_MODE).get()" in shot, "the still reads a location without asking the stored setting")
    for call in (r"cameraUiWrapper\.captureSessionHandler\.SetCaptureParameter\(CaptureRequest\.JPEG_GPS_LOCATION,\s*currentLocation\)",
                 r"stillImageCapture\.setLocation\(currentLocation\)"):
        need(re.search(call, shot), f"captureStillPicture no longer calls {call}")
        need(not re.search(r"if\s*\(\s*currentLocation\s*!=\s*null\s*\)\s*\{?\s*" + call, shot),
             "a null fix skips the GPS key again, leaving an earlier capture's coordinates in the request")


def check_S54():
    """[S-54] the share activity writes to EXTRA_OUTPUT only with the caller's ClipData write grant, and refuses before the camera opens otherwise"""
    # audit 2026-12-07: any app could name a Uri only GlassCam could write and have it overwritten
    src = read(jfile("ActivityGlassCamShare.java"))
    grant = method_body(src, "isCallerGrantedOutput")
    for what in ("FLAG_GRANT_WRITE_URI_PERMISSION", "getClipData()", "resolveContentProvider", "getPackageName()"):
        need(what in grant, f"isCallerGrantedOutput no longer checks {what}")
    create = method_body(src, "onCreate")
    m = re.search(r"if\s*\(outputUri == null \|\| !isCallerGrantedOutput\(callerIntent, outputUri\)\)\s*\{([^}]*)\}", create)
    need(m and "RESULT_CANCELED" in m.group(1) and "finish();" in m.group(1) and "return;" in m.group(1),
         "an ungranted EXTRA_OUTPUT is not refused in onCreate")
    need('openOutputStream(outputUri, "wt")' in src, "the output is no longer truncated as it is written")


def check_S55():
    """[S-55] over the lock screen only the system's secure actions start GlassCam; the pager holds the camera alone, gear and gallery ask for an unlock, the cell shows this session's captures"""
    # audit 2026-12-07: settings and the whole gallery were a swipe away on a locked phone, and the
    # secure_camera extra let any app start that mode through the exported launcher activity
    secure = re.sub(r"//[^\n]*", "", method_body(read(jfile("SecureCamera.java")), "checkSecure"))
    need("Extra(" not in secure and "getExtras()" not in secure,
         "an intent extra starts the lock-screen camera again")
    main = read(jfile("ActivityGlassCamMain.java"))
    locked = method_body(main, "isLockedSecureCamera")
    need("mSecureCamera.isSecureCamera()" in locked and re.search(r"return keyguard != null && keyguard\.isKeyguardLocked\(\);", locked),
         "isLockedSecureCamera no longer asks the keyguard")
    unlock = method_body(main, "runUnlocked")
    need(re.search(r"if \(!isLockedSecureCamera\(\)\) \{\s*then\.run\(\);\s*return;\s*\}", unlock)
         and re.search(r"requestDismissKeyguard\(this,[^;]*onDismissSucceeded\(\)\s*\{\s*then\.run\(\);", unlock, re.S),
         "runUnlocked runs its action on a locked phone")
    pager = read(jfile("NextGenCameraUiSlidePagerAdapter.java"))
    need(re.search(r"return\s+cameraOnly\s*\?\s*1\s*:\s*3\s*;", method_body(pager, "getCount")),
         "the locked pager holds more than the camera page")
    frag = read(jfile("NextGenMainFragment.java"))
    slide = method_body(frag, "initScreenSlide")
    need(re.search(r"boolean cameraOnly = isLockedSecureCamera\(\);", slide)
         and re.search(r"new NextGenCameraUiSlidePagerAdapter\([^;]*,\s*cameraOnly\)", slide),
         "the pager is no longer built from whether the phone is locked")
    need(re.search(r"!uiViewPagerAdapter\.isCameraOnly\(\) && isLockedSecureCamera\(\)\)\s*initScreenSlide\(\);",
                   method_body(frag, "onResume")),
         "a phone locked again after an unlock keeps the full pager")
    need("runUnlocked(" in method_body(frag, "openSettings"), "the gear opens the settings without an unlock")
    cell = read(jfile("NextGenGalleryButton.java"))
    need("runUnlocked(open)" in cell, "the gallery cell opens the viewer without an unlock")
    need(re.search(r"locked\s*\?\s*sessionCapture\s*:", method_body(cell, "refresh")),
         "the locked gallery cell shows captures older than this session")


def native_def(src, name):
    """Body of the C++ member DngWriter::name, brace-matched from its definition."""
    i = src.find(f"DngWriter::{name}(")
    return method_body(src[i:], name) if i >= 0 else ""


def check_S56():
    """[S-56] the native unpackers refuse a buffer shorter than their frame, copyString allocates its terminator, the stacker reads every strip"""
    # audit 2026-12-07: reads past a short buffer, a one-byte overflow in copyString, a heap
    # overflow in the stacker on a multi-strip DNG, rawSize unset on the direct-buffer path
    writer = read(os.path.join(NATIVE, "DngWriter.cpp"))
    for name, size in (("processTight", r"\(size_t\)dngProfile->rowSize \* dngProfile->rawheight"),
                       ("processLoose", r"\(size_t\)dngProfile->rowSize \* dngProfile->rawheight"),
                       ("processSXXX16crop", r"\(size_t\)dngProfile->rawwidht \* dngProfile->rawheight \* 2")):
        need(re.search(r"const size_t needed = " + size + r";\s*if \(rawSize <= 0 \|\| needed > \(size_t\)rawSize\)\s*\{[^}]*return;",
                       native_def(writer, name)),
             f"{name} no longer refuses a buffer shorter than its frame")
    # MIPI10 rows start every packed width rounded up to 8 bytes: legacy dumps pad the height and the
    # page, so rawSize / height is no stride there (review of #6: every row sheared)
    need(re.search(r"stride = -\(-5 \* dngProfile->rawwidht >> 5\) << 3;\s*if \(stride < shouldberowsize\s*"
                   r"\|\| \(size_t\)stride \* \(height - 1\) \+ shouldberowsize > \(size_t\)rawSize\)\s*\{[^}]*return;",
                   native_def(writer, "process10tight")),
         "process10tight no longer reads MIPI rows at the packed width rounded to 8, bounded by the buffer")
    need(re.search(r"stride = rawSize / height;\s*if \(stride < shouldberowsize\)\s*\{[^}]*return;", native_def(writer, "process12tight")),
         "process12tight no longer measures its stride against the buffer")
    raw = read(jfile("RawImageCapture.java"))
    need(re.search(r"int stride = \(\(5 \* width \+ 31\) >> 5\) << 3;", raw) and "buffer.get(bytes, r * stride, n)" in raw,
         "Camera2 RAW10 is no longer repacked to the stride the native unpacker reads")
    stuff = native_def(writer, "writeRawStuff")
    sixteen = re.search(r"const bool sixteenBitInput = ([^;]*);", stuff)
    need(sixteen and all(t in sixteen.group(1) for t in
                         ("COMPRESSION_JPEG", "RAW_16BIT_TO_10BIT", "RAW_16BIT_TO_12BIT", "rawType == RAW_16BIT\n", "QUADBAYER_16BIT")),
         "a 16-bit path left the input size check")
    need(re.search(r"sixteenBitInput && \(rawSize <= 0\s*\|\| \(size_t\)dngProfile->rawwidht \* dngProfile->rawheight \* 2 > \(size_t\)rawSize\)\)\s*\{[^}]*return;", stuff),
         "the 16-bit paths no longer check the input's size")
    fd = read(os.path.join(NATIVE, "RawToDng.cpp"))
    need(re.search(r"writer->rawSize\s*=", fd[fd.find("SetBayerDataBufferFD"):]), "the direct-buffer path leaves rawSize unset")
    jni = read(os.path.join(NATIVE, "JniUtils.h"))
    copy = jni[jni.find("copyString("):jni.find("copyfloatArray(")]
    need("new char[len + 1]" in copy and "memcpy(out, fsp, len + 1)" in copy, "copyString no longer allocates its terminator")
    stack = read(os.path.join(NATIVE, "DngStacker.cpp"))
    need(re.search(r"tstrip_t strips = TIFFNumberOfStrips\(tif\);\s*for \(tstrip_t s = 0; s < strips; s\+\+\)\s*\{\s*tmsize_t n = TIFFReadRawStrip\(tif, s,", stack),
         "the stacker no longer reads every strip of a frame")
    opens = re.findall(r"(\w+) = TIFFOpen\([^;]*\);\s*(if \(\w+ == NULL\))?", stack)
    need(opens and all(test == f"if ({var} == NULL)" for var, test in opens),
         "a file libtiff cannot open is used unchecked")


def check_S57():
    """[S-57] a RAW capture's DNG pairs its image with the result of the same SENSOR_TIMESTAMP, and RAW10 is copied before its Image closes"""
    # audit 2026-12-07: a leftover result or image was paired with the next frame's, and the RAW10
    # save task read an Image already closed (IllegalStateException)
    cap = read(jfile("AbstractImageCapture.java"))
    drop = method_body(cap, "dropMismatchedPair")
    need("CaptureResult.SENSOR_TIMESTAMP" in drop and "image.getTimestamp()" in drop, "frames are no longer paired by timestamp")
    need(re.search(r"if \(image\.getTimestamp\(\) < resultTs\) \{\s*image\.close\(\);\s*image = null;\s*\} else \{\s*result = null;", drop),
         "a mismatched pair no longer drops its older half")
    need(re.search(r"task = null;\s*result = null;", method_body(cap, "resetTask")), "a frame's result outlives its task again")
    need(re.search(r"if \(image != null\)\s*image\.close\(\);\s*image = next;", method_body(cap, "onImageAvailable")),
         "an unpaired image is replaced without a close")
    save = method_body(cap, "getSaveTask")
    need("SAVE_TASK_WAIT_MS" in save and re.search(r"if \(left <= 0\)", save) and "this.wait(left);" in save,
         "getSaveTask can wait forever for an image")
    for name in ("onImageAvailable", "setCaptureResult"):
        body = method_body(cap, name)
        need("dropMismatchedPair();" in body and body.index("dropMismatchedPair();") < body.index("createTask();"),
             f"{name} builds a save task before dropping a mismatched pair")
    raw = read(jfile("RawImageCapture.java"))
    need(re.search(r"pairsResultByTimestamp\(\)\s*\{\s*return true;", raw), "RAW captures no longer pair by timestamp")
    need(re.search(r"process_rawWithDngConverter\(bytes, DngProfile\.Mipi,", raw), "RAW10 hands the Image itself to the save task again")


def check_S58():
    """[S-58] Af-Bracket takes the burst setting's count, never divides by zero, and puts back the AF mode and focus distance it found"""
    # audit 2026-12-07 (D3): PICSTOTAKE was the setting's index ("1" is index 0): a division by zero
    src = read(jfile("AfBracketApi2.java"))
    start = method_body(src, "onStartTakePicture")
    need("PICSTOTAKE = BurstCounter.getBurstCount();" in start, "Af-Bracket takes the burst setting's index again")
    need(re.search(r"return PICSTOTAKE > 1 \? range / \(PICSTOTAKE - 1\) : 0;", method_body(src, "stepFor")),
         "the focus step divides by PICSTOTAKE - 1 unguarded")
    need("/ (PICSTOTAKE" not in src.replace(method_body(src, "stepFor"), ""), "a focus step is computed outside stepFor again")
    need("afModeBefore = cameraUiWrapper.captureSessionHandler.getPreviewParameter(CaptureRequest.CONTROL_AF_MODE)" in start
         and "focusDistanceBefore = cameraUiWrapper.captureSessionHandler.getPreviewParameter(CaptureRequest.LENS_FOCUS_DISTANCE)" in start,
         "Af-Bracket no longer saves the AF mode and focus distance it found")
    fin = method_body(src, "finishCapture")
    need(re.search(r"BurstCounter\.getImageCaptured\(\) >= BurstCounter\.getBurstCount\(\)", fin)
         and "SetPreviewParameter(CaptureRequest.CONTROL_AF_MODE, afModeBefore" in fin
         and "LENS_FOCUS_DISTANCE, focusDistanceBefore" in fin,
         "the last bracket frame no longer restores the AF mode and focus distance")


def check_S59():
    """[S-59] the interval loop waits a bounded time for each save, a stop wakes it, and an older run's loop ends itself"""
    # audit 2026-12-07 (B1): an untimed wait() with no flag; a restart ran two loops
    src = read(jfile("IntervalHandler.java"))
    wait = method_body(src, "awaitCapture")
    need("waitForCaptureEnd.wait(Math.min(left, MODULE_POLL_MS));" in wait and "CAPTURE_WAIT_MS" in wait and "!captureDone" in wait,
         "the loop waits for a save without a deadline or a flag")
    need(re.search(r"while \(\(!captureDone \|\| module\.isWorking\(\)\) && working && run == myRun\)", wait),
         "a late second save notice (JPEG+DNG) lets the next capture start while one runs")
    need(src.count("armCapture();\n") == 2 and re.search(r"armCapture\(\);\s*module\.SuperDoTheWork\(\);", src)
         and "captureDone = false;" in method_body(src, "armCapture"),
         "a notice left from the previous capture ends the next wait at once")
    start = method_body(src, "startInterval")
    need(re.search(r"synchronized \(waitForCaptureEnd\) \{\s*if \(!working\)\s*return;", start),
         "a cancel between StartInterval and the loop leaves a handler nobody releases")
    need("waitForCaptureEnd.wait();" not in src, "an untimed wait is back in the interval loop")
    need(re.search(r"captureDone = true;[^\n]*\n\s*waitForCaptureEnd\.notifyAll\(\);", method_body(src, "notifyImageCaptured")),
         "a notify that comes before the wait is lost again")
    cancel = method_body(src, "CancelInterval")
    need("run++;" in cancel and "waitForCaptureEnd.notifyAll();" in cancel, "a stop no longer wakes and retires the waiting loop")
    need(re.search(r"return working && run == myRun;", method_body(src, "isCurrent")), "a loop no longer checks that its run is current")
    need(re.search(r"while \([^\n]*&& isCurrent\(myRun\)\)", src), "the loop runs on after its run was replaced")
    need("private final SuperDoWork picmodule;" in src, "Destroy can null the module the next run calls (the handler outlives DestroyModule)")
    api2 = read(jfile("IntervalApi2.java"))
    need("intervalHandler.notifyImageCaptured();" in method_body(api2, "internalFireOnWorkFailed"),
         "a failed save no longer ends the interval's wait")
    need("module_isWorking = false;" in method_body(api2, "IntervalCaptureIsDone"),
         "a finished run leaves the module 'working', so the next press stops instead of starting")


def check_S60():
    """[S-60] pause and resume: the recording session's close rebuilds no torn-down preview, each activity keeps its camera handler, and a resume with no camera calls nothing on it"""
    # audit 2026-12-07 (D7, B2, B3)
    video = read(jfile("VideoModuleApi2.java"))
    rec = video[video.find("recordingSessionCallback = new StateCallback"):]
    need(re.search(r"if \(restartPreviewOnClose\.getAndSet\(false\)\)[^\n]*\n\s*startPreview\(\);", method_body(rec, "onClosed")),
         "the recording session's onClosed restarts the preview unconditionally again")
    destroy = method_body(video, "DestroyModule")
    need("stopRecording(true, false);" in destroy and "restartPreviewOnClose.set(true)" not in video,
         "tearing the module down lets the recording session's close rebuild the preview")
    need("restartPreviewOnClose.set(false);" in destroy and destroy.index("restartPreviewOnClose.set(false);") < destroy.index("stopRecording(true, false);"),
         "tearing the module down no longer cancels the preview restart before the stop")
    need(re.search(r"private void stopRecording\(boolean removesurface\) \{\s*stopRecording\(removesurface, true\);", video)
         and "restartPreviewOnClose.set(restartPreview);" in video,
         "a stop the person asked for no longer brings the preview back")
    th = read(jfile("CameraThreadHandler.java"))
    need(re.search(r"if \(cameraThreadHandler == owner\)\s*cameraThreadHandler = null;", method_body(th, "close")),
         "closing drops another activity's camera handler again")
    mgr = read(jfile("CameraApiManager.java"))
    need("CameraThreadHandler.close(cameraThreadHandler);" in method_body(mgr, "destroy"), "an activity no longer closes only its own handler")
    resume = method_body(mgr, "onResume")
    need("CameraThreadHandler.install(cameraThreadHandler);" in resume, "a resumed activity no longer takes its camera handler back")
    need(re.search(r"else if \(cam != null && !cam\.isCameraOpen\(\)\)", resume) and "camera.isCameraOpen()" not in resume,
         "a resume during the feature detector calls into a missing camera again")


def check_S61():
    """[S-61] a DNG save holds back the next still until an Image is free, and the platform DNG writer closes everything on every path"""
    # audit 2026-12-07 (D8): five held Images ran the reader dry; DngCreator's unchecked exceptions killed the save thread
    cap = read(jfile("AbstractImageCapture.java"))
    need(re.search(r"while \(imagesHeldByTasks >= max_images - 1\)", method_body(cap, "awaitFreeImage")),
         "the free-Image wait no longer counts the Images save tasks hold")
    need(re.search(r"finally \{\s*synchronized \(heldLock\) \{\s*imagesHeldByTasks--;", cap), "a finished save task no longer gives its Image back")
    need("task = holdingImage(task);" in read(jfile("RawImageCapture.java")), "a RAW save task no longer counts its held Image")
    still = method_body(read(jfile("PictureModuleApi2.java")), "captureStillPicture")
    need("capture.awaitFreeImage(FREE_IMAGE_WAIT_MS)" in still, "a still is requested without waiting for a free Image")
    dng = read(jfile("ImageTaskDngConverter.java"))
    body = method_body(dng, "process")
    need(re.search(r"catch \(IOException \| RuntimeException ex\)", body), "DngCreator's unchecked exceptions escape the save thread again")
    need(body.index("dngCreator = new DngCreator(") > body.index("try"), "the DngCreator is built outside the try")
    need(re.search(r"finally \{\s*if \(dngCreator != null\)\s*dngCreator\.close\(\);\s*if \(image != null\)\s*image\.close\(\);", body),
         "the Image or the creator is not closed on every path")
    need("try (OutputStream out = fileholder.getOutputStream())" in body, "the DNG's output stream is left open")


def check_S62():
    """[S-62] a failed save is deleted and reported as failed, never as a capture; the native writer says when it refused the data"""
    # audit 2026-12-07 (F2): failed writes were reported as captures
    writer = read(os.path.join(NATIVE, "DngWriter.cpp"))
    need(writer.count("rawRefused = true;") >= 12, "a native unpacker refuses its data without telling WriteDNG")
    wd = native_def(writer, "WriteDNG")
    need("rawRefused = false;" in wd and "writeFailed = false;" in wd
         and wd.rstrip().rstrip("}").rstrip().endswith("return !rawRefused && !writeFailed;"),
         "WriteDNG no longer reports a refused frame or a failed write")
    need(writer.count("writeFailed = true;") >= 15, "a libtiff write error (full storage) is reported as written again")
    need(re.search(r"if \(!TIFFFlush\(tif\)\)\s*writeFailed = true;", wd) and re.search(r"if \(!TIFFWriteDirectory\(tif\)\)\s*writeFailed = true;", wd),
         "a failed directory write or flush is reported as written")
    need(wd.count("return false;") == 2, "WriteDNG reports a file that did not open, or a frame with no data, as written")
    jni = read(os.path.join(NATIVE, "RawToDng.cpp"))
    need("return written ? JNI_TRUE : JNI_FALSE;" in jni, "the JNI WriteDNG drops the writer's result")
    r2d = read(jfile("RawToDng.java"))
    need("private native boolean WriteDNG(" in r2d and "return written;" in method_body(r2d, "WriteDngWithProfile"),
         "WriteDngWithProfile no longer returns whether it wrote")
    save = read(jfile("ImageSaveTask.java"))
    raw = method_body(save, "saveRawToDng")
    need(raw.count("written = rawToDng.WriteDngWithProfile(profile);") == 2 and "reportSave(fileholder, written);" in raw,
         "a DNG save is reported whatever the writer said")
    jpeg = method_body(save, "saveJpeg")
    need(re.search(r"outStream\.flush\(\);\s*\}\s*written = true;", jpeg) and "reportSave(fileholder, written);" in jpeg,
         "a JPEG save is reported before its stream is closed")
    task = read(jfile("ImageTask.java"))
    need("fileListController().reportFailedSave(" in method_body(task, "deleteFailedSave"), "a failed save is deleted without telling the person")
    uri = method_body(read(jfile("UriHolder.java")), "delete")
    need(re.search(r"if \(DocumentsContract\.isDocumentUri\(context, mediaStoreUri\)\) \{\s*try \{\s*return DocumentsContract\.deleteDocument\(", uri),
         "a failed save under the picked folder (SAF) is not deleted")
    need(re.search(r"if \(written\) \{\s*moduleInterface\.internalFireOnWorkDone\(fileholder\);\s*return;\s*\}\s*deleteFailedSave\(fileholder\);\s*moduleInterface\.internalFireOnWorkFailed\(\);",
                   method_body(save, "reportSave")), "a failed save is reported as a capture or left on disk")
    need("internalFireOnWorkDone(" not in jpeg and "internalFireOnWorkDone(" not in raw, "a save path reports a capture without checking it")
    dng = method_body(read(jfile("ImageTaskDngConverter.java")), "process")
    need(re.search(r"if \(written\)\s*moduleInterface\.internalFireOnWorkDone\(fileholder\);\s*else\s*moduleInterface\.internalFireOnWorkFailed\(\);", dng)
         and re.search(r"if \(!written\)\s*deleteFailedSave\(fileholder\);", dng),
         "the platform DNG path reports or keeps a failed file")
    pic = read(jfile("PictureModuleApi2.java"))
    need("fireOnWorkFinish(filesSaved.toArray(" in method_body(pic, "internalFireOnWorkFailed"),
         "a burst whose last save failed no longer hands on its other frames")


def check_S63():
    """[S-63] the converter writes each raw into its own DNG through that DNG's own URI, reads the whole raw, and deletes only a DNG it made or truncated"""
    # audit 2026-12-07 (F1): a batch wrote every raw into the first file; findFile(name) returned null on SAF
    src = read(jfile("DngConvertingFragment.java"))
    need(not re.search(r"private\s+BaseHolder\s+out\s*;", src), "the converter's output is a field shared by every raw again")
    body = method_body(src, "convertRawToDng")
    need("BaseHolder out = null;" in body, "the converter no longer makes a fresh output per raw")
    need("findFile(" not in body and "String target = holderUri(out);" in body, "the output is looked up again by name instead of its own URI")
    need("available()" not in src and "readAll(in)" in body, "the converter reads only what the stream says is available")
    need(re.search(r"if \(created \|\| opened\) \{", body), "a failed conversion deletes an existing DNG it never opened, or leaves an empty one")
    need("written = dng.WriteDngWithProfile(dngprofile);" in body, "the converter ignores whether the DNG was written")
    need(re.search(r"String dngName = dngNameFor\(baseHolder\.getName\(\)\);\s*if \(dngName == null\)\s*return null;", body),
         "the output name is no longer the input's with its extension swapped (a .raw got its own name back)")
    need("ext.equalsIgnoreCase(FileEnding.DNG)" in method_body(src, "dngNameFor"), "a DNG input is converted onto itself")
    need(re.search(r"if \(out == baseHolder \|\| [^\n]*holderUri\(out\)\.equals\(holderUri\(baseHolder\)\)\)\)\s*return null;", body),
         "the converter can open its own source for writing and truncate it")


def check_S64():
    """[S-64] a geotag comes from a fix at most 5 minutes old; a clearly newer fix wins, otherwise the smaller accuracy radius"""
    # audit 2026-12-07 (F7): no age check on two fixes, an inverted accuracy test, a 300 ms window for one
    src = re.sub(r"/\*.*?\*/", "", read(jfile("LocationManager.java")), flags=re.S)
    need("MAX_FIX_AGE_NS = 5L * 60 * 1_000_000_000L" in src, "the geotag's age limit is no longer 5 minutes")
    need(re.search(r"SystemClock\.elapsedRealtimeNanos\(\) - location\.getElapsedRealtimeNanos\(\)", method_body(src, "isFresh")),
         "a fix is aged on the wall clock (or not at all) again")
    better = method_body(src, "getBetterLocation")
    need(re.search(r"return radius1 < radius2 \? location1 : location2;", better), "the wider accuracy radius wins again")
    need(re.search(r"if \(!fresh1\)\s*return fresh2 \? location2 : null;", better), "a stale fix can still win")
    need("currentTimeMillis() - 300" not in src, "a new fix has to be under 300 ms old again")
    need(re.search(r"return isFresh\(location\) \? location : null;", method_body(src, "getCurrentLocation")),
         "a stale fix is handed to the capture")


def check_S65():
    """[S-65] a Camera2 series stops on a shutter press after the frame in flight; a failed, unsent or throwing frame cannot leave it running"""
    # review of #8: the shutter started a second series instead, and a failed frame left it marked running
    pic = read(jfile("PictureModuleApi2.java"))
    work = method_body(pic, "DoWork")
    need(re.search(r"if \(seriesRunning\)\s*\{[^}]*stopSeriesRequested = true;", work)
         and work.index("seriesRunning") < work.index("takePicture"), "a shutter press during a series does not stop it")
    take = method_body(pic, "takePicture")
    need("stopSeriesRequested = false;" in take and take.index("stopSeriesRequested = false;") < take.index("seriesRunning = isBurstCapture;"),
         "a new series inherits an old stop request, or loses a press made as it starts")
    need("filesSaved.clear();" in take, "a series whose last frame failed hands its files on with the next one")
    finish = method_body(pic, "finishCapture")
    need(re.search(r"if \(stopSeriesRequested\)\s*BurstCounter\.setBurstCount\(BurstCounter\.getImageCaptured\(\)\);", finish),
         "a stopped series still takes its remaining frames")
    need(re.search(r"catch \(NullPointerException ex\) \{[^}]*seriesRunning = false;", finish), "a frame that throws leaves the series running")
    need("seriesRunning = false;" in method_body(pic, "onSesssionRdy") and "stopSeriesRequested = false;" in method_body(pic, "onSesssionRdy"),
         "a finished series stays marked running or keeps its stop request")
    still = method_body(pic, "captureStillPicture")
    need(re.search(r"if \(!cameraUiWrapper\.captureSessionHandler\.StartImageCapture\(captureController\)\)\s*\{[^}]*"
                   r"stopSeriesRequested = true;\s*mBackgroundHandler\.post\(\(\) -> \{\s*finishCapture\(\);", still),
         "a frame that was never sent leaves the series waiting for a callback (or ends it nested in a bracket's finishCapture)")
    failed = method_body(pic, "onCaptureFailed")
    need(re.search(r"if \(flushed\)\s*return;\s*finishCapture\(\);\s*internalFireOnWorkFailed\(\);", failed),
         "a failed frame does not end its capture, hand the burst on, or a flushed one can end the next capture")
    ctrl = read(jfile("CaptureController.java"))
    need("rdyToSaveImg.onCaptureFailed(failure.getReason() == CaptureFailure.REASON_FLUSHED);" in method_body(ctrl, "onCaptureFailed"),
         "the capture callback ignores a failed frame, or does not say it was flushed")
    need(re.search(r"public boolean StartImageCapture\(", read(jfile("CaptureSessionHandler.java"))), "StartImageCapture does not say whether it sent the frame")
    need("BurstCounter.getImageCaptured() >= BurstCounter.getBurstCount()" in method_body(read(jfile("AeBracketApi2.java")), "finishCapture"),
         "a stopped AE bracket does not give the AE mode back")


def check_S66():
    """[S-66] a recording the recorder ends by itself is stopped the normal way"""
    vid = read(jfile("VideoModuleApi2.java"))
    prep = method_body(vid, "startPreviewVideo")
    err = prep.split("setErrorListener", 1)[1].split("setInfoListener", 1)[0]
    need("recorderEndedRecording();" in err, "Camera2: a recorder error leaves the recording marked running")
    info = prep.split("setInfoListener", 1)[1]
    need(re.search(r"MAX_DURATION_REACHED\)\s*\{[^}]*recorderEndedRecording\(\);", info),
         "Camera2: the maximum duration ends the recording but not its state")
    need("recordnextFile" not in vid, "Camera2: the pre-Android-8 roll-over (dead at minSdk 30) is still the duration path")
    ended = method_body(vid, "recorderEndedRecording")
    need(re.search(r"if \(isRecording\)\s*stopRecording\(true\);", ended), "Camera2: the recorder's own end does not go through stopRecording")
    v1 = read(jfile("AbstractVideoModule.java"))
    err1 = method_body(v1, "prepareRecorder").split("setErrorListener", 1)[1].split("});", 1)[0]
    need("endRecording();" in err1, "Camera1: a recorder error leaves the recording marked running")
    end1 = method_body(v1, "endRecording")
    need(all(s in end1 for s in ("isWorking = false;", "recorder.reset();", "fireOnWorkFinish(", "sendStopToUi();")),
         "Camera1: an ended recording is not cleared, freed and reported")
    need("endRecording();" in method_body(v1, "stopRecording"), "Camera1: a stop and a recorder error end the recording differently")


def check_S67():
    """[S-67] Camera1: a burst counts as running; a refused or empty picture ends the burst or bracket; an interval run that ends lets the next press start"""
    pic = read(jfile("PictureModule.java"))
    need(re.search(r"return isBurstCapture && waitForPicture;", method_body(pic, "isCaptureRunning")), "Camera1: a burst does not count as running")
    need(re.search(r"protected volatile boolean waitForPicture;", pic) and re.search(r"private volatile boolean isBurstCapture", pic),
         "Camera1: the capture flags BACK reads are not volatile")
    need(re.search(r"if \(!cameraHolder\.TakePicture\(PictureModule\.this\)\)\s*captureRefused\(\);", method_body(pic, "DoWork")),
         "Camera1: a refused picture leaves the capture running")
    refused = method_body(pic, "captureRefused")
    need(all(s in refused for s in ("isWorking = false;", "waitForPicture = false;", "isBurstCapture = false;", "image_capture_stop")),
         "Camera1: captureRefused does not clear the capture")
    taken = method_body(pic, "onPictureTaken")
    need(re.search(r"if\s*\(data == null\)\s*\{[^}]*--burstcount <= 0\)\s*endCapture\(\);", taken), "Camera1: an empty picture never ends its burst")
    need(re.search(r"public boolean TakePicture\(", read(jfile("CameraHolder.java"))), "Camera1: TakePicture does not say whether the camera took it")
    br = read(jfile("BracketModule.java"))
    need(len(re.findall(r"if \(!cameraHolder\.TakePicture\(BracketModule\.this\)\)\s*captureRefused\(\);", br)) == 2,
         "Camera1: a refused bracket frame leaves the bracket running")
    need(re.search(r"if \(data == null\)\s*\{[^}]*captureRefused\(\);", method_body(br, "onPictureTaken")), "Camera1: an empty bracket frame leaves the bracket running")
    need("setExposureToCamera();" in method_body(br, "captureRefused"), "Camera1: an ended bracket keeps its last exposure step")
    need(re.search(r"if \(!cameraHolder\.TakePicture\(PictureModuleMTK\.this\)\)\s*captureRefused\(\);", read(jfile("PictureModuleMTK.java"))),
         "MTK: a refused picture leaves the module working")
    # second review of #8: a press during a capture got a refused picture whose captureRefused ended the capture in flight
    for name, src in (("PictureModule", pic), ("BracketModule", br), ("PictureModuleMTK", read(jfile("PictureModuleMTK.java")))):
        # the first statement of the posted run, after its comment lines (string-split, not a regex:
        # a repeated comment group backtracks exponentially, CodeQL on #8)
        run = method_body(src, "DoWork").partition("mBackgroundHandler.post(() -> {")[2]
        lines = [l.strip() for l in run.splitlines() if l.strip() and not l.strip().startswith("//")]
        guard = "\n".join(lines[:4])
        need(lines and lines[0] == "if (waitForPicture) {" and "return;" in guard.split("}", 1)[0],
             f"{name}: a press during a capture can end the one in flight")
    iv = read(jfile("IntervalModuleCamera1.java"))
    need("module_isWorking = false;" in method_body(iv, "IntervalCaptureIsDone"), "Camera1: after a run ends by itself the next press only 'stops' it")
    need("intervalHandler.IsWorking() || super.isCaptureRunning()" in method_body(iv, "isCaptureRunning"),
         "Camera1: the interval counts a single frame's working flag as running")


def check_S68():
    """[S-68] BACK is refused only while the camera is open"""
    refuse = method_body(read(jfile("ActivityGlassCamMain.java")), "refuseBackWhileCapturing")
    need(re.search(r"!camera\.isCameraOpen\(\)\)\s*return false;", refuse), "a closed or failed camera keeps BACK refused")
    # second review of #8: Camera1's error callback only logged, so its camera stayed "open"
    holder = read(jfile("CameraHolder.java"))
    open1 = method_body(holder, "OpenCamera")
    need(re.search(r"cameraError = false;\s*mCamera\.setErrorCallback\(\(error, camera1\) -> \{[^}]*cameraError = true;", open1),
         "Camera1: a camera error is not remembered (or a reopened camera keeps an old one)")
    need(re.search(r"return cameraIsOpen && !\(cameraHolder != null && cameraHolder\.hasCameraError\(\)\);",
                   method_body(read(jfile("Camera1.java")), "isCameraOpen")), "Camera1: a camera that reported an error still counts as open")


def check_S69():
    """[S-69] Qualcomm ISO and shutter priority run with auto exposure on, as auto does"""
    # audit D4: after a full manual exposure, the priority modes kept CONTROL_AE_MODE_OFF and the manual shutter
    qc = read(jfile("AeManagerCamera2Qcom.java"))
    body = method_body(qc, "setAeMode")
    cases = re.split(r"\bcase (\w+):|\bdefault:", body)
    # re.split with one group: [pre, name1, text1, name2, text2, ..., None(default), text]
    seg = {(cases[i] or "default"): cases[i + 1] for i in range(1, len(cases) - 1, 2)}
    for name in ("iso_priority", "shutter_priority", "default"):
        need("autoExposureOn();" in seg.get(name, ""), f"{name} does not turn auto exposure back on")
    need("autoExposureOn();" not in seg.get("manual", "x autoExposureOn();"), "manual turns auto exposure on")
    # review of #9: run on every ISO/shutter step, it re-applied the flash each time (a torch blinked)
    need(re.search(r"boolean aeBackOn = activeAeState == AeStates\.manual \|\| aeIsOff\(\);\s*activeAeState = aeState;", body)
         and all(re.search(r"if \(aeBackOn\)\s*autoExposureOn\(\);", seg.get(n, "")) for n in ("iso_priority", "shutter_priority")),
         "a priority mode turns auto exposure on at every ISO or shutter step")
    on = method_body(qc, "autoExposureOn")
    need(all(s in on for s in ("CaptureRequest.CONTROL_AE_MODE,CaptureRequest.CONTROL_AE_MODE_ON",
                               "exposureCompensation.setViewState(AbstractParameter.ViewState.Enabled);",
                               "flash.setStringValue(flash.getStringValue(), true);")),
         "auto exposure comes back without AE on, exposure compensation or the chosen flash")


def check_S70():
    """[S-70] the AE precapture and AF triggers go out with one frame and the preview request is back to IDLE after it"""
    # audit D5: START stayed in the preview request (and, after a metering tap, in the still request)
    csh = read(jfile("CaptureSessionHandler.java"))
    send = method_body(csh, "sendTriggers")
    need(send and send.index("CONTROL_AE_PRECAPTURE_TRIGGER_START") < send.index("capture();") < send.index("CONTROL_AE_PRECAPTURE_TRIGGER_IDLE")
         and send.index("CONTROL_AF_TRIGGER_START") < send.index("capture();") < send.index("CONTROL_AF_TRIGGER_IDLE"),
         "a trigger is not START for one capture and IDLE after it")
    need("sendTriggers(true, false);" in method_body(csh, "StartAePrecapture"), "StartAePrecapture leaves START in the preview request")
    need("PRECAPTURE_TRIGGER" not in re.sub(r"//[^\n]*", "", method_body(csh, "setMeteringArea")),
         "a metering tap puts a precapture trigger in the repeating requests")
    focus = method_body(csh, "SetFocusArea")
    hs = focus.split("else", 1)[0] if "isHighSpeedSession" in focus else ""
    need("CONTROL_AF_TRIGGER_IDLE" in hs[hs.find("captureBurst"):], "a high-speed focus tap leaves AF_TRIGGER_START in the preview request")
    pic = read(jfile("PictureModuleApi2.java"))
    need("_TRIGGER_START" not in pic and "sendTriggers(aeOn, waitForAf);" in method_body(pic, "startPreCapture"),
         "the still's precapture sets a trigger the preview request keeps")


def check_S71():
    """[S-71] a still waits only for what it started: no AE wait with AE off, an AF wait only under continuous AF"""
    # audit D9: with AE off and AF on, every photo sat out the 1 s precapture timeout
    pic = read(jfile("PictureModuleApi2.java"))
    take = method_body(pic, "takePicture")
    need(re.search(r"if \(\(settingsManager\.hasCamera2Features\(\) && aeOn\)\s*\|\|", take) and "startPreCapture(aeOn);" in take,
         "the precapture condition no longer says what it means")
    pre = method_body(pic, "startPreCapture")
    need("(!aeOn || (aeAfLocker.getAeTriggerSeen() && aeAfLocker.getAeLock()))" in pre
         and "(!waitForAf || (aeAfLocker.getAfTriggerSeen() && aeAfLocker.getAfLock()))" in pre,
         "a still with AE off waits for an AE lock that cannot come, or a lock from before the trigger counts")
    need(not re.search(r"\(aeAfLocker\.getAeLock\(\) \|\| hitTimeoutLocked\(\)\)", pre), "an AE-only wait is back")
    cb = read(jfile("CameraValuesChangedCaptureCallback.java"))
    flash_case = cb.partition("case CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED:")[2].partition("break;")[0]
    need("aeAfLocker.setAeLocked(true);" in flash_case, "an AE that settles on flash-required never ends the wait")
    # review of #9: a result from a frame sent before the trigger set the lock, so a flash photo was
    # taken before precapture ran; a trigger counts once its own frame's result is back
    done = method_body(cb, "onCaptureCompleted")
    wait_at = done.find("waitForAe_af_lock.on_Ae_Af_Lock(aeAfLocker);")
    need(wait_at >= 0 and wait_at < done.find("aeAfLocker.setAeTriggerSeen();") and wait_at < done.find("aeAfLocker.setAfTriggerSeen();"),
         "a trigger counts as seen before its own frame's result has been judged")
    need("aeAfLocker.resetTriggers();" in method_body(cb, "setWaitForAe_af_lock"), "a new wait inherits an old trigger")
    for state in ("CONTROL_AE_STATE_PRECAPTURE", "CONTROL_AE_STATE_SEARCHING"):
        need("aeAfLocker.setAeLocked(false);" in cb.partition(f"case CaptureResult.{state}:")[2].partition("break;")[0],
             f"{state} leaves an earlier settled state counting")


def check_S72():
    """[S-72] a tap focuses and meters where the finger is: placed on the drawn preview, a left/top/width/height rectangle inside the array"""
    # audit D6
    fih = read(jfile("FocusImageHandler.java"))
    to = method_body(fih, "toPreview")
    need(all(s in to for s in ("getDrawnLeft()", "getDrawnTop()", "getDrawnWidth()", "getDrawnHeight()",
                               "float nx = (x - left) / dw;", "float ny = (y - top) / dh;")),
         "a tap is not placed on the frame as drawn")
    # review of batch 3: the normal preview fits the frame inside a view that fills its parent, and the
    # GL view is centred against the real display, so each preview says where it drew the frame
    normal = read(jfile("NormalPreview.java"))
    need("float s = Math.min(Math.max(vw, vh) / frameW, Math.min(vw, vh) / frameH);" in method_body(normal, "fitted")
         and "fitted()[0]" in method_body(normal, "getDrawnWidth"),
         "the normal preview reports its view, or turns a portrait frame landscape, instead of the frame as fitted")
    touch = read(jfile("ImageViewTouchAreaHandler.java"))
    need("Math.min(previewController.getMargineTop() + previewController.getDrawnHeight(), previewController.getViewHeight())" in touch,
         "the metering area can be dragged off the screen")
    need("glPreview.getDrawnLeft()" in method_body(read(jfile("OpenGLPreview.java")), "getDrawnLeft"),
         "the GL preview's left edge is not the margin scale() laid it out at")
    pc = read(jfile("PreviewController.java"))
    need("return getDrawnLeft();" in method_body(pc, "getMargineLeft") and "return getDrawnTop();" in method_body(pc, "getMargineTop"),
         "the view's margins come from the stream's size again")
    c1 = read(os.path.join(J, "glasscam", "cam", "apis", "camera1", "FocusHandler.java"))
    rect1 = method_body(c1, "getFocusRect")
    need(rect1.count("-= dif;") == 4 and "+= dif;" not in rect1, "Camera1 shrinks the focus area at the left or top edge")
    need("getFocusRect((float) x / width, (float) y / height, width, height)" in method_body(c1, "SetMeteringAreas"),
         "Camera1 metering takes pixels as fractions")
    need("toPreview(x, y)" in method_body(fih, "OnClick") and "1/ vw" not in fih, "a tap is normalised by the view again")
    drag = fih[fih.find("onAreaCHanged"):fih.find("OnAreaClick")]
    need("toPreview(x, y)" in drag, "the metering drag passes raw pixels")
    fh = read(os.path.join(J, "glasscam", "cam", "apis", "camera2", "FocusHandler.java"))  # Camera1 has one too
    need("new MeteringRectangle(x_pos - focusSize, y_pos - focusSize, 2 * focusSize, 2 * focusSize," in method_body(fh, "translateScreenToCameraPos"),
         "the rectangle gets right/bottom where width/height belong")
    need("Math.max(focusSize, Math.min(in, max - focusSize))" in method_body(fh, "clamp"), "the clamp pushes a far edge outward")
    need(re.search(r"translateScreenToCameraPos\(\(float\) x / width, \(float\) y / height\)", method_body(fh, "SetMeteringAreas")),
         "Camera2 metering takes pixels as fractions")
    gl = method_body(read(jfile("GLPreview.java")), "scale")
    need("drawnLeft = layout.leftMargin;" in gl and "drawnWidth = layout.width;" in gl and "drawnHeight = layout.height;" in gl,
         "the GL preview does not say where it is drawn")


def check_S73():
    """[S-73] GlassCam AE reads the preview's mean luma, 0..255"""
    # audit U1: a per-pixel x1e6 sum wrapped after ~17 white pixels and was divided by the workgroup count
    shader = read(os.path.join(ROOT, "app", "src", "main", "assets", "shader", "computeAvgLuma.csh"))
    need("atomicAdd(luma[0], uint(lum + 0.5));" in shader and "1000000" not in shader, "the shader's luma sum can wrap")
    rend = read(jfile("MainRenderer.java"))
    need("(float) (width / 16 * 16) * (float) (height / 16 * 16)" in rend and "1000000f" not in rend and "& 0xffffffffL" in rend,
         "the luma sum is not divided by the pixels added")
    # review of #9: with a real luma the uncapped correction overshot and hunted
    ae = read(jfile("GlassCamAeManger.java"))
    need("evboost = Math.max(0, Math.min(evboost, MAX_EVBOOST));" in ae and "MAX_EVBOOST = 3.0;" in ae
         and "measureMeter.reset();" in method_body(ae, "start"),
         "GlassCam AE's brightness correction is uncapped or carried over from the last start")


def check_S74():
    """[S-74] RawToDng holds and fences the ExifInfo and GpsInfo it was given until WriteDNG returns"""
    # audit N4: their finalizers free the native structs the writer points at
    r = read(jfile("RawToDng.java"))
    need("private ExifInfo exifInfo;" in r and "private GpsInfo gpsInfo;" in r, "RawToDng keeps only the native pointers")
    need("exifInfo = exifData;" in method_body(r, "setExifData") and "gpsInfo = gps;" in method_body(r, "SetGpsData"),
         "the EXIF or GPS object is not held")
    w = r[r.find("boolean written = WriteDNG(byteBuffer);"):]
    need(w and all(f"Reference.reachabilityFence({o});" in w for o in ("exifInfo", "gpsInfo", "opCode", "profile", "profile.matrixes")),
         "nothing keeps an object whose finalizer frees what the writer reads alive through WriteDNG")
    need("rawToDng.SetGpsData(gpsInfo);" in read(jfile("ImageSaveTask.java")), "the save hands over the GPS buffer without its owner")


def check_S75():
    """[S-75] the stacker writes the mean of every merged frame, with the first frame's illuminants"""
    # audit N7: each frame was averaged with the running result, and the illuminants were swapped
    stack = re.sub(r"//[^\n]*", "", read(os.path.join(NATIVE, "DngStacker.cpp")))
    need("sum.assign(samples, 0);" in stack and "(sum[i] + merged / 2) / merged" in stack, "the stacked sample is not a mean")
    need(not re.search(r"px = \(px \+", stack), "a running average is back")
    need("return count == frame.size();" in stack and "|| bits != bitdeep)" in stack,
         "a short frame, or one of another bit depth, is merged into the mean")
    need(len(re.findall(r"catch \(const std::bad_alloc &\)\s*\{\s*LOGD\(", stack)) == 2,
         "a phone that cannot allocate the stack, or its output, aborts the app")
    need(re.search(r"uint16_t illum1 = 21, illum2 = 17;", stack)
         and "TIFFGetField(tif, TIFFTAG_CALIBRATIONILLUMINANT1, &v)" in stack and "TIFFGetField(tif, TIFFTAG_CALIBRATIONILLUMINANT2, &v)" in stack
         and "TIFFSetField(tif, TIFFTAG_CALIBRATIONILLUMINANT1, illum1);" in stack and "TIFFSetField(tif, TIFFTAG_CALIBRATIONILLUMINANT2, illum2);" in stack,
         "the stacker's illuminants are not the first frame's")


# --------------------------------------------------------------------------------------------

def main():
    checks = {re.match(r"\[(S-\d\d)\]", fn.__doc__).group(1): fn for name, fn in globals().items() if name.startswith("check_S")}
    all_tags = re.findall(r"\[(S-\d\d)\]", read(SPEC))
    tagged = set(all_tags)
    fails = 0

    def report(tag, ok, text):
        nonlocal fails
        print(f"{'ok  ' if ok else 'FAIL'} {tag}  {text}")
        if not ok:
            fails += 1

    try:
        name, code = revision()
        report("rev ", True, f"SPEC.md revision {name} / {code} = build.gradle")
    except Fail as e:
        report("rev ", False, str(e))
    # a tag certifies the one clause it follows (SPEC.md header): the same tag on two clauses would
    # certify a second claim its check never looked at (T7 and D4 both carried S-13 until 4.3.90)
    for tag in sorted(t for t in tagged if all_tags.count(t) > 1):
        report(tag, False, f"tagged {all_tags.count(tag)} times in SPEC.md; a tag certifies one clause")
    for tag in sorted(tagged - set(checks)):
        report(tag, False, "tagged in SPEC.md but has no check")
    for tag in sorted(set(checks) - tagged):
        report(tag, False, "has a check but no tag in SPEC.md")
    for tag in sorted(checks):
        fn = checks[tag]
        title = fn.__doc__.split("]", 1)[1].strip()
        try:
            fn()
            report(tag, True, title)
        except Fail as e:
            report(tag, False, f"{title} -- {e}")
        except Exception as e:  # a missing file or a moved anchor is a failure too, not a crash
            report(tag, False, f"{title} -- {type(e).__name__}: {e}")
    print(f"{len(checks)} checks, {fails} failing")
    sys.exit(1 if fails else 0)


if __name__ == "__main__":
    main()
