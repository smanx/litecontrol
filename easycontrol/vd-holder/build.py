"""Reproducible build for app/src/main/res/raw/vd_holder.jar (LiteVdHolder)."""
import os
import shutil
import subprocess
import tempfile
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
SDK = os.environ.get("ANDROID_HOME") or os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk")
ANDROID_JAR = os.path.join(SDK, "platforms", "android-34", "android.jar")
BUILD_TOOLS = os.path.join(SDK, "build-tools", "36.0.0")
D8 = os.path.join(BUILD_TOOLS, "d8.bat")
OUT_JAR = os.path.normpath(os.path.join(HERE, "..", "app", "src", "main", "res", "raw", "vd_holder.jar"))

def main():
    tmp = tempfile.mkdtemp(prefix="vd_holder_build_")
    try:
        classes_dir = os.path.join(tmp, "classes")
        dex_dir = os.path.join(tmp, "dex")
        os.makedirs(classes_dir)
        os.makedirs(dex_dir)
        subprocess.run([
            "javac", "--release", "8", "-encoding", "UTF-8",
            "-cp", ANDROID_JAR, "-d", classes_dir,
            os.path.join(HERE, "LiteVdHolder.java"),
        ], check=True)
        class_files = [
            os.path.join(r, f)
            for r, _, fs in os.walk(classes_dir)
            for f in fs if f.endswith(".class")
        ]
        subprocess.run([D8, "--min-api", "26", "--output", dex_dir] + class_files, check=True)
        dex_path = os.path.join(dex_dir, "classes.dex")
        with zipfile.ZipFile(OUT_JAR, "w", compression=zipfile.ZIP_DEFLATED) as z:
            z.write(dex_path, "classes.dex")
        print("built", OUT_JAR, os.path.getsize(OUT_JAR), "bytes")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

if __name__ == "__main__":
    main()
