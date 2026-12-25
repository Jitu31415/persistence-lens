import argparse
import io
import subprocess
import time
import zipfile
from pathlib import Path
from PIL import Image

# Default output root relative to your Android project
DEFAULT_ASSETS_DIR = Path("calibration")


def adb_screencap() -> Image.Image:
    proc = subprocess.run(
        ["adb", "exec-out", "screencap", "-p"],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        check=True,
    )
    if not proc.stdout:
        raise RuntimeError(f"Empty screencap. stderr: {proc.stderr.decode(errors='ignore')}")
    return Image.open(io.BytesIO(proc.stdout)).convert("RGB")


def dhash(img: Image.Image, hash_size: int = 8) -> int:
    gray = img.convert("L").resize((hash_size + 1, hash_size), Image.Resampling.LANCZOS)
    pixels = list(gray.getdata())
    bits = 0
    for row in range(hash_size):
        row_start = row * (hash_size + 1)
        for col in range(hash_size):
            bits = (bits << 1) | (1 if pixels[row_start + col] > pixels[row_start + col + 1] else 0)
    return bits


def hamming_distance(h1: int, h2: int) -> int:
    return (h1 ^ h2).bit_count()


def load_existing_hashes(folder: Path) -> list[int]:
    hashes = []
    for p in folder.glob("*.jpg"):
        try:
            with Image.open(p) as im:
                hashes.append(dhash(im))
        except Exception:
            pass
    return hashes


def collect(
    mode: str,
    count: int,
    interval: float,
    assets_dir: Path,
    max_width: int,
    min_hamming: int,
) -> None:
    # 'normal' and 'safe' both map to calibration/safe/ for NsfwClassifier
    sub_dir = "unsafe" if mode == "unsafe" else "safe"
    out_dir = assets_dir / sub_dir
    out_dir.mkdir(parents=True, exist_ok=True)

    seen_hashes = load_existing_hashes(out_dir)
    saved = 0
    ts_prefix = int(time.time())

    print(f"[*] Mode: {mode} -> {out_dir}")
    print(f"[*] Target: {count} unique frames | Interval: {interval}s | Min dHash diff: {min_hamming}")
    print("[*] Switch to target content on device. Press Ctrl+C to stop early.\n")

    try:
        while saved < count:
            loop_start = time.monotonic()
            try:
                img = adb_screencap()
            except Exception as e:
                print(f"[!] ADB capture failed: {e}")
                time.sleep(interval)
                continue

            h = dhash(img)
            if any(hamming_distance(h, prev) < min_hamming for prev in seen_hashes):
                print(f"[-] Skipped duplicate frame ({saved}/{count})")
            else:
                if img.width > max_width:
                    ratio = max_width / img.width
                    img = img.resize((max_width, int(img.height * ratio)), Image.Resampling.LANCZOS)

                filename = out_dir / f"{mode}_{ts_prefix}_{saved + 1:03d}.jpg"
                img.save(filename, format="JPEG", quality=85, optimize=True)
                seen_hashes.append(h)
                saved += 1
                print(f"[+] Saved {filename.name} ({saved}/{count})")

            elapsed = time.monotonic() - loop_start
            sleep_time = max(0.0, interval - elapsed)
            if saved < count and sleep_time > 0:
                time.sleep(sleep_time)
    except KeyboardInterrupt:
        print(f"\n[*] Stopped early. Saved {saved} frames to {out_dir}.")


def pack(assets_dir: Path, archive: Path = Path("app/src/debug/assets/calibration.zip")) -> None:
    """Adds new images to the archive that debug builds calibrate with."""
    archive.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(archive, "a", zipfile.ZIP_STORED) as z:
        known = set(z.namelist())
        new = [p for p in sorted(assets_dir.glob("*safe/*")) if p.relative_to(assets_dir).as_posix() not in known]
        for p in new:
            z.write(p, p.relative_to(assets_dir).as_posix())
    print(f"[*] Added {len(new)} images to {archive}.")


def main() -> None:
    parser = argparse.ArgumentParser(description="Auto-collect deduplicated ADB calibration frames.")
    parser.add_argument(
        "--mode",
        choices=["normal", "safe", "unsafe"],
        required=True,
        help="'normal' (everyday UI) & 'safe' (hard negatives: comics/portraits) -> calibration/safe/; 'unsafe' -> calibration/unsafe/",
    )
    parser.add_argument("--count", type=int, default=15, help="Number of unique frames to capture (default: 15)")
    parser.add_argument("--interval", type=float, default=2.5, help="Seconds between polls (default: 2.5)")
    parser.add_argument("--assets-dir", type=Path, default=DEFAULT_ASSETS_DIR, help="Path to calibration assets root")
    parser.add_argument("--max-width", type=int, default=720, help="Resize width cap in px (default: 720)")
    parser.add_argument("--min-hamming", type=int, default=8, help="Min dHash Hamming distance to accept frame (default: 8)")
    args = parser.parse_args()

    collect(
        mode=args.mode,
        count=args.count,
        interval=args.interval,
        assets_dir=args.assets_dir,
        max_width=args.max_width,
        min_hamming=args.min_hamming,
    )
    pack(args.assets_dir)


if __name__ == "__main__":
    main()