"""setup_ble 이 출력한 라벨 정보로 QR 라벨을 만들고, 필요하면 바로 인쇄한다.

QR 형식 (docs/APP_SPEC.md 4.4):  UG1:<MAC 12자리 16진수>:<PIN 6자리>
라벨: 40 x 30 mm 간격 라벨, 203 dpi (320 x 240 도트), 흑백 1 비트 - Marklife X2 기준
  왼쪽: QR 코드 / 오른쪽: UMBRELLA, 기기 ID(MAC 끝 6자리), PIN 숫자(QR 을 못 찍을 때 수동 입력용)
  내용은 가장자리에서 2 mm 안쪽에만 둔다 (간격 센서 위치 오차 ±0.5 mm 흡수)

사용
  python tools/make_qr.py                    # QR 문자열 붙여넣기 -> labels/UMBRELLA-<ID>.png 저장
  python tools/make_qr.py --print --no-save  # 파일을 남기지 않고 X2 로 바로 인쇄 (권장)
  python tools/make_qr.py --print            # 저장 + 인쇄
  python tools/make_qr.py --copies 2 --print --no-save

입력은 getpass 로 받아 화면과 셸 기록에 PIN 이 남지 않는다.
저장한 파일에는 PIN 이 들어 있다. labels/ 는 .gitignore 에 포함되어 있으며,
저장소/메신저/클라우드에 올리지 말 것. 인쇄 후에는 파일을 지워도 된다.
"""
from __future__ import annotations

import argparse
import getpass
import re
import sys
from pathlib import Path

PAYLOAD_RE = re.compile(r"^UG1:([0-9A-F]{12}):(\d{6})$")

DOTS_PER_MM = 8              # 203 dpi
LABEL_W, LABEL_H = 40 * DOTS_PER_MM, 30 * DOTS_PER_MM     # 320 x 240
MARGIN = 2 * DOTS_PER_MM                                   # 2 mm 안전 여백
QR_BOX = 6                                                 # QR 한 칸 = 6 도트 = 0.75 mm


def load_font(size: int, bold: bool = True):
    from PIL import ImageFont

    names = ("arialbd.ttf", "DejaVuSans-Bold.ttf") if bold else ("arial.ttf", "DejaVuSans.ttf")
    for name in names + ("/System/Library/Fonts/Supplemental/Arial Bold.ttf",):
        try:
            return ImageFont.truetype(name, size)
        except OSError:
            continue
    return ImageFont.load_default(size=size)


def parse_payload(payload: str) -> tuple[str, str]:
    m = PAYLOAD_RE.match(payload)
    if not m:
        raise ValueError("형식이 다릅니다. 예: UG1:884AEA72C66C:xxxxxx (MAC 12자리 대문자 16진수, PIN 6자리)")
    return m.group(1), m.group(2)


def render_label(payload: str):
    """40 x 30 mm 라벨 이미지 (PIL '1' 모드, 320 x 240)."""
    import qrcode
    from PIL import Image, ImageDraw

    mac, pin = parse_payload(payload)
    dev_id = mac[-6:]

    qr = qrcode.QRCode(error_correction=qrcode.constants.ERROR_CORRECT_M, box_size=QR_BOX, border=2)
    qr.add_data(payload)
    qr.make(fit=True)
    qr_img = qr.make_image(fill_color="black", back_color="white").convert("1")
    if qr_img.height > LABEL_H - 2 * MARGIN:
        raise ValueError(f"QR 이 라벨보다 큽니다 ({qr_img.height}px)")

    img = Image.new("1", (LABEL_W, LABEL_H), 1)
    d = ImageDraw.Draw(img)
    d.fontmode = "1"                      # 감열 인쇄용: 안티앨리어싱 없이 선명하게
    qr_x = MARGIN
    qr_y = (LABEL_H - qr_img.height) // 2
    img.paste(qr_img, (qr_x, qr_y))

    # 오른쪽 글자 영역: 각 줄은 영역 폭에 맞게 글자 크기를 줄인다
    tx0 = qr_x + qr_img.width + 4
    tw = LABEL_W - MARGIN - tx0
    lines = [
        ("UMBRELLA", 20, True, 10),
        ("ID", 15, False, 0),
        (dev_id, 22, True, 12),
        ("PIN", 15, False, 0),
        (f"{pin[:3]} {pin[3:]}", 26, True, 0),
    ]

    def fit(text, size, bold):
        while size > 8:
            f = load_font(size, bold)
            l, t, r, b = d.textbbox((0, 0), text, font=f)
            if r - l <= tw:
                return f, (l, t, r, b)
            size -= 1
        f = load_font(size, bold)
        return f, d.textbbox((0, 0), text, font=f)

    fitted = [(text, *fit(text, size, bold), gap) for text, size, bold, gap in lines]
    total = sum((bb[3] - bb[1]) + 4 + gap for _, _, bb, gap in fitted) - 4
    y = (LABEL_H - total) // 2
    for text, f, (l, t, r, b), gap in fitted:
        x = tx0 + (tw - (r - l)) // 2 - l
        d.text((x, y - t), text, font=f, fill=0)
        y += (b - t) + 4 + gap
    return img, dev_id


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--out", type=Path, default=Path("labels"), help="저장 폴더 (기본 %(default)s)")
    ap.add_argument("--print", dest="do_print", action="store_true", help="X2 로 바로 인쇄 (tools/print_label.py)")
    ap.add_argument("--no-save", action="store_true", help="PNG 를 저장하지 않음 (--print 와 함께)")
    ap.add_argument("--copies", type=int, default=1, help="인쇄 매수 (기본 1)")
    ap.add_argument("--port", default="COM6", help="프린터 블루투스 직렬 포트 (기본 %(default)s)")
    args = ap.parse_args()
    if args.no_save and not args.do_print:
        ap.error("--no-save 는 --print 와 함께 써야 합니다")

    try:
        import qrcode  # noqa: F401
        import PIL  # noqa: F401
    except ImportError:
        print("필요한 패키지가 없습니다: pip install -r tools/requirements.txt", file=sys.stderr)
        return 1

    # 입력 화면에 PIN 이 다시 보이지 않도록 getpass 로 받는다
    raw = getpass.getpass("setup_ble 의 'QR:' 뒤 문자열을 붙여넣고 Enter (화면에 표시되지 않음): ")
    payload = raw.strip().removeprefix("QR:").strip().upper()
    try:
        img, dev_id = render_label(payload)
    except ValueError as e:
        print(e, file=sys.stderr)
        return 1

    if not args.no_save:
        args.out.mkdir(parents=True, exist_ok=True)
        out = args.out / f"UMBRELLA-{dev_id}.png"
        img.save(out, dpi=(203, 203))
        print(f"라벨 저장: {out}")
        print("PIN 이 들어 있는 파일입니다. 인쇄 후 삭제하거나 안전한 곳에 보관하세요. (저장소에는 올라가지 않음)")

    if args.do_print:
        sys.path.insert(0, str(Path(__file__).resolve().parent))
        import print_label as pl

        bits, bpr, height = pl.to_1bpp(img, pl.X2_LABEL_W, pl.X2_OFFSET_X, offset_y=pl.X2_OFFSET_Y)
        raster = pl.cmd_raster(bits, bpr, height)
        for i in range(args.copies):
            print(f"인쇄 {i + 1}/{args.copies} (ID {dev_id})")
            rc = pl.print_x2_com(args.port, pl.x2_job(raster, pl.X2_DENSITY))
            if rc:
                return rc
    return 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
