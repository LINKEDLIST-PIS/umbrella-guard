"""Marklife X2 (L11 프로토콜) 라벨 출력 - Windows BLE (bleak).

연결 통로 (2026-12-05 실기기 확인, 펌웨어 V1.5.2)
  서비스 FF00:  FF02 = 송신(쓰기), FF01 = 응답(Notify), FF03 = 흐름 제어(Notify)
  - 연결 직후 FF03 으로 "01 04"(크레딧 4) 와 "02 DC 00"(패킷 최대 220 바이트)가 온다.
  - 패킷 하나를 쓸 때마다 크레딧 1 을 쓰고, 프린터가 "01 n" 으로 n 개를 돌려준다.
  주의: Windows 블루투스 직렬 포트(COM)와 서비스 E7810A71 은 조회에는 답하지만 인쇄는 되지 않았다.

L11 프로토콜 (tomLadder/thermoprint 의 Marklife P12/P15 구현과 같은 명령)
  10 FF 10 00 TT          농도(thickness)
  00 x15                  깨우기
  10 FF F1 02             인쇄 시작
  1D 76 30 00 WL WH HL HH 1bpp 이미지 (가로 바이트 수, 세로 줄 수, 리틀 엔디언, MSB 먼저, 1 = 검정)
  1D 0C                   다음 라벨 간격까지 이동 (간격 라벨)
  10 FF F1 45             인쇄 끝
  조회: 10 FF 40 상태(00 = 정상), 10 FF 50 F1 배터리(00 64 = 100%), 10 FF 20 F1 펌웨어

사용 (프린터와 연결된 폰 앱은 먼저 끊을 것)
  python tools/print_label.py --status                   # 상태/배터리/펌웨어만 확인 (인쇄 안 함)
  python tools/print_label.py --calibrate --dry-run      # 눈금 라벨 이미지만 저장 (인쇄 안 함)
  python tools/print_label.py --calibrate                # 눈금 라벨 1 장 인쇄 (위치 확인용)
  python tools/print_label.py labels/UMBRELLA-72C66C.png # 이미지 1 장 인쇄

주의: QR 라벨 PNG 에는 PIN 이 들어 있다. 이 스크립트는 이미지를 PC 와 프린터 사이(BLE)에서만 보낸다.
"""
from __future__ import annotations

import argparse
import asyncio
import sys
import time
from pathlib import Path

DOTS_PER_MM = 8          # 203 dpi
DEFAULT_HEAD_PX = 384    # P12/P15 와 같은 48 mm 헤드로 가정 (X2 는 미확인 -> --calibrate 로 확인)
DEFAULT_NAME = "X2-52C8-BLE"

TX = "0000ff02-0000-1000-8000-00805f9b34fb"
RX = "0000ff01-0000-1000-8000-00805f9b34fb"
CX = "0000ff03-0000-1000-8000-00805f9b34fb"


# ------------------------------------------------------------------ L11 명령
def cmd_thickness(level: int) -> bytes:
    return bytes([0x10, 0xFF, 0x10, 0x00, level & 0xFF])


WAKEUP = bytes(15)
ENABLE = bytes([0x10, 0xFF, 0xF1, 0x02])
STOP = bytes([0x10, 0xFF, 0xF1, 0x45])
# 같은 10 FF 계열의 다른 기종에서 쓰는 시작/끝 명령 (--variant fe)
ENABLE_FE = bytes([0x10, 0xFF, 0xFE, 0x01])
STOP_FE = bytes([0x10, 0xFF, 0xFE, 0x45])

# ---- X2 (공식 Marklife 앱의 X2Protocol, 프로토콜 번호 9) ----
# 앱 com.feioou.deliprint.yxq 의 factory/protocol/X2Protocol.getData + BaseProtocol 분석 (2026-12-05)
X2_PAPER_GAP = bytes([0x1F, 0x80, 0x02, 0x20])      # 용지 종류: 간격 라벨 (0x30 검은 표시, 0x40 기타)
X2_ENABLE = bytes([0x1F, 0xC0, 0x01, 0x00])          # 인쇄 시작
X2_STOP = bytes([0x1F, 0xC0, 0x01, 0x01])            # 인쇄 끝


def x2_density(level: int) -> bytes:                  # 1F 70 02 DD (앱 기본 8)
    return bytes([0x1F, 0x70, 0x02, level & 0xFF])


def x2_adjust_position(n: int) -> bytes:              # 1F 11 nn (첫 장 81, 마지막 장 80, 중간 96)
    return bytes([0x1F, 0x11, n & 0xFF])


def x2_location(a: int, b: int) -> bytes:             # 1F 12 aa bb (간격 라벨: 32, 0)
    return bytes([0x1F, 0x12, a & 0xFF, b & 0xFF])


# X2 + 40x30 mm 간격 라벨 기본값 (2026-12-05 눈금 라벨로 확인)
X2_LABEL_W = 320          # 40 mm x 8 도트 (앱도 라벨 폭 기준으로 이미지를 만든다)
X2_OFFSET_X = -2          # 인쇄가 오른쪽으로 약 0.25 mm 밀려서 왼쪽으로 2 도트 보정
X2_OFFSET_Y = 0           # 세로는 보정 없음이 가장 잘 맞음 (웹 앱 눈금 라벨로 재확인)
X2_DENSITY = 8            # 앱 기본 농도


def x2_job(raster: bytes, density: int) -> bytes:
    """간격 라벨 1 장 (첫 장이자 마지막 장) - 앱 getData 순서 그대로"""
    return (X2_PAPER_GAP + x2_density(density) + X2_ENABLE + x2_adjust_position(81)
            + raster + x2_location(32, 0) + X2_STOP + x2_adjust_position(80))
POSITION_TO_GAP = bytes([0x1D, 0x0C])
FEED_100_DOTS = bytes([0x1B, 0x4A, 100])
STATUS = bytes([0x10, 0xFF, 0x40])
BATTERY = bytes([0x10, 0xFF, 0x50, 0xF1])
FIRMWARE = bytes([0x10, 0xFF, 0x20, 0xF1])

STATUS_CODES = {0x01: "용지 없음", 0x02: "덮개 열림", 0x03: "과열", 0x04: "배터리 부족"}


def cmd_raster(bits: bytes, bytes_per_row: int, height: int) -> bytes:
    head = bytes([0x1D, 0x76, 0x30, 0x00,
                  bytes_per_row & 0xFF, (bytes_per_row >> 8) & 0xFF,
                  height & 0xFF, (height >> 8) & 0xFF])
    return head + bits


# ------------------------------------------------------------------ 이미지
def to_1bpp(img, head_px: int, offset_x: int, threshold: int = 128,
            offset_y: int = 0) -> tuple[bytes, int, int]:
    """이미지를 헤드 폭에 맞춘 1bpp 데이터로 바꾼다.
    offset_x/offset_y (도트, 1 도트 = 0.125 mm) 만큼 옮긴다. 음수면 왼쪽/위로. 넘치는 부분은 자른다."""
    from PIL import Image

    g = img.convert("L")
    canvas = Image.new("L", (head_px, g.height), 255)
    canvas.paste(g, (offset_x, offset_y))
    bytes_per_row = (head_px + 7) // 8
    out = bytearray()
    px = canvas.load()
    for y in range(canvas.height):
        for bx in range(bytes_per_row):
            b = 0
            for bit in range(8):
                x = bx * 8 + bit
                if x < head_px and px[x, y] < threshold:
                    b |= 0x80 >> bit
            out.append(b)
    return bytes(out), bytes_per_row, canvas.height


def calibration_image(head_px: int, label_h_mm: float):
    """헤드 전체 폭 눈금 + 5 mm 간격 숫자 + 테두리. 라벨에 어디까지 찍히는지 보고 폭과 위치를 잰다."""
    from PIL import Image, ImageDraw, ImageFont

    h = int(label_h_mm * DOTS_PER_MM)
    img = Image.new("L", (head_px, h), 255)
    d = ImageDraw.Draw(img)
    try:
        font = ImageFont.truetype("arial.ttf", 18)
    except OSError:
        font = ImageFont.load_default()
    d.rectangle([0, 0, head_px - 1, h - 1], outline=0, width=2)          # 헤드 전체 테두리
    for mm in range(0, head_px // DOTS_PER_MM + 1):
        x = mm * DOTS_PER_MM
        long_tick = mm % 5 == 0
        d.line([x, 0, x, 40 if long_tick else 18], fill=0, width=2 if long_tick else 1)
        d.line([x, h - (40 if long_tick else 18), x, h - 1], fill=0, width=2 if long_tick else 1)
        if long_tick and 0 < mm < head_px // DOTS_PER_MM:
            d.text((x - 8, 44), str(mm), font=font, fill=0)
    for mm in range(0, int(label_h_mm) + 1, 5):                           # 세로 눈금 (위에서부터 mm)
        y = mm * DOTS_PER_MM
        d.line([0, y, 24, y], fill=0, width=2)
        if 10 <= mm <= label_h_mm - 5:                                    # 가로 눈금 숫자/아래 끝과 겹치지 않게
            d.text((28, y - 9), str(mm), font=font, fill=0)
    d.text((head_px // 2 - 70, h // 2 - 10), "X2 CALIBRATION", font=font, fill=0)
    d.text((head_px // 2 - 18, 70), "TOP", font=font, fill=0)            # 이미지 위쪽 = 먼저 찍히는 줄
    return img


# ------------------------------------------------------------------ BLE
class Printer:
    """FF02 로 보내고, FF03 크레딧이 있을 때만 패킷을 쓴다."""

    def __init__(self, name: str, verbose: bool = False):
        self.name = name
        self.verbose = verbose
        self.client = None
        self.credits = 0
        self.packet = 95                 # FF03 "02 LL HH" 를 받으면 그 값으로 바꾼다
        self.credit_event = asyncio.Event()
        self.rx: asyncio.Queue[bytes] = asyncio.Queue()

    def _on_cx(self, _, data: bytearray):
        if len(data) >= 2 and data[0] == 0x01:
            self.credits += data[1]
            self.credit_event.set()
        elif len(data) >= 3 and data[0] == 0x02:
            self.packet = max(20, data[1] | (data[2] << 8))
        if self.verbose:
            print(f"  FF03 {data.hex(' ')} (크레딧 {self.credits}, 패킷 {self.packet})")

    def _on_rx(self, _, data: bytearray):
        self.rx.put_nowait(bytes(data))
        if self.verbose:
            print(f"  FF01 {data.hex(' ')}")

    async def __aenter__(self):
        from bleak import BleakClient, BleakScanner

        dev = await BleakScanner.find_device_by_name(self.name, timeout=10)
        if dev is None:
            raise RuntimeError(f"{self.name} 를 찾지 못했습니다 (폰 앱 연결 해제, 프린터 전원 확인)")
        self.client = BleakClient(dev, timeout=15)
        await self.client.connect()
        await self.client.start_notify(CX, self._on_cx)
        await self.client.start_notify(RX, self._on_rx)
        await asyncio.sleep(0.5)          # 처음 크레딧과 패킷 크기 알림을 기다린다
        return self

    async def __aexit__(self, *exc):
        if self.client and self.client.is_connected:
            await self.client.disconnect()

    async def write(self, data: bytes):
        for i in range(0, len(data), self.packet):
            while self.credits <= 0:
                self.credit_event.clear()
                try:
                    await asyncio.wait_for(self.credit_event.wait(), timeout=5)
                except asyncio.TimeoutError:
                    raise RuntimeError("프린터가 5 초 동안 크레딧을 주지 않았습니다 (흐름 제어 멈춤)")
            self.credits -= 1
            await self.client.write_gatt_char(TX, data[i:i + self.packet], response=False)

    async def query(self, cmd: bytes, wait: float = 1.0) -> bytes:
        while not self.rx.empty():
            self.rx.get_nowait()
        await self.write(cmd)
        try:
            return await asyncio.wait_for(self.rx.get(), timeout=wait)
        except asyncio.TimeoutError:
            return b""

    async def status(self) -> str:
        r = await self.query(STATUS)
        if not r:
            return "응답 없음"
        if r[0] == 0x00:
            return "정상"
        if r[0] == 0xFF and len(r) > 1:
            return STATUS_CODES.get(r[1], f"알 수 없음 0x{r[1]:02X}")
        return "응답 " + r.hex(" ")

    async def battery(self) -> str:
        r = await self.query(BATTERY)
        return f"{r[-1]}%" if len(r) >= 2 else ("응답 없음" if not r else r.hex(" "))

    async def firmware(self) -> str:
        r = await self.query(FIRMWARE)
        return r.decode("ascii", "replace") if r else "응답 없음"


def print_x2_com(port: str, job: bytes | None) -> int:
    """X2 에 COM(SPP)으로 작업 하나를 보낸다. job 이 None 이면 상태만 확인. 다른 스크립트에서도 쓴다."""
    import serial

    try:
        s = serial.Serial(port, 115200, timeout=1.0, write_timeout=10)
    except serial.SerialException as e:
        print(f"{port} 를 열 수 없습니다 ({e}). 폰의 Marklife 앱을 종료하고 프린터 전원을 확인하세요.",
              file=sys.stderr)
        return 1
    try:
        def query(cmd: bytes, wait: float = 0.8) -> bytes:
            s.reset_input_buffer()
            s.write(cmd)
            time.sleep(wait)
            return s.read(s.in_waiting or 0)

        def status() -> str:
            r = query(STATUS)
            if not r:
                return "응답 없음"
            if r[0] == 0x00:
                return "정상"
            if r[0] == 0xFF and len(r) > 1:
                return STATUS_CODES.get(r[1], f"알 수 없음 0x{r[1]:02X}")
            return "응답 " + r.hex(" ")

        st = status()
        bat = query(BATTERY)
        fw = query(FIRMWARE)
        print(f"프린터 상태: {st}, 배터리: {f'{bat[-1]}%' if len(bat) >= 2 else '?'}, "
              f"펌웨어: {fw.decode('ascii', 'replace') if fw else '?'} (via {port})")
        if job is None:
            return 0
        if st != "정상":
            print("상태가 정상이 아니라 인쇄하지 않습니다.", file=sys.stderr)
            return 1
        t = time.monotonic()
        for i in range(0, len(job), 512):
            s.write(job[i:i + 512])
            time.sleep(0.02)
        s.flush()
        print(f"전송 완료 ({len(job)} 바이트, {time.monotonic() - t:.1f} 초). 인쇄를 기다리는 중...")
        time.sleep(3)
        extra = s.read(s.in_waiting or 0)
        if extra:
            # 0xAA = 인쇄 완료 (thermoprint 의 응답 해석과 같음, X2 실측에서도 확인)
            print(f"인쇄 중 받은 응답: {extra.hex(' ')}" + (" (인쇄 완료)" if 0xAA in extra else ""))
        print(f"인쇄 후 상태: {status()}")
    finally:
        s.close()
    return 0


def run_com(args, job: bytes | None) -> int:
    """클래식 블루투스 직렬 포트(SPP). 공식 앱과 같은 통로."""
    return print_x2_com(args.port, job)


async def run(args, job: bytes | None) -> int:
    async with Printer(args.name, args.verbose) as p:
        st = await p.status()
        print(f"프린터 상태: {st}, 배터리: {await p.battery()}, 펌웨어: {await p.firmware()}, 패킷 {p.packet} 바이트")
        if job is None:
            return 0
        if st != "정상":
            print("상태가 정상이 아니라 인쇄하지 않습니다.", file=sys.stderr)
            return 1
        t = time.monotonic()
        await p.write(job)
        print(f"전송 완료 ({len(job)} 바이트, {time.monotonic() - t:.1f} 초). 인쇄를 기다리는 중...")
        await asyncio.sleep(3)
        print(f"인쇄 후 상태: {await p.status()}")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("image", nargs="?", type=Path, help="인쇄할 이미지 (PNG)")
    ap.add_argument("--name", default=DEFAULT_NAME, help="프린터 BLE 이름 (기본 %(default)s)")
    ap.add_argument("--protocol", choices=["x2", "l11"], default="x2",
                    help="x2 = 공식 앱 X2 순서(기본), l11 = thermoprint P12/P15 순서")
    ap.add_argument("--via", choices=["com", "ble"], default="com",
                    help="com = 블루투스 직렬 포트(공식 앱과 같은 통로, 기본), ble = FF02")
    ap.add_argument("--port", default="COM6", help="--via com 일 때 포트 (기본 %(default)s)")
    ap.add_argument("--density", type=int, default=X2_DENSITY, help="X2 농도 (앱 기본 %(default)s)")
    ap.add_argument("--head-px", type=int, default=None,
                    help="이미지 폭 픽셀 (기본: x2 = 320 = 40 mm 라벨, l11 = 384)")
    # 2026-12-05 눈금 라벨 측정: X2 + 40x30 간격 라벨에서 인쇄가 오른쪽/아래로 약 0.25 mm(2 도트) 밀림
    ap.add_argument("--offset-x", type=int, default=None,
                    help="가로 보정 도트 (+ 오른쪽, - 왼쪽, 1 도트 = 0.125 mm. 기본: x2 = -2, l11 = 0)")
    ap.add_argument("--offset-y", type=int, default=None,
                    help="세로 보정 도트 (+ 아래, - 위. 기본: x2 = 0, l11 = 0)")
    ap.add_argument("--label-h-mm", type=float, default=30, help="라벨 세로 mm (눈금 라벨용, 기본 %(default)s)")
    ap.add_argument("--thickness", type=int, default=2, help="농도 (기본 %(default)s)")
    ap.add_argument("--continuous", action="store_true", help="연속 용지 (간격 이동 대신 100 dot 이송)")
    ap.add_argument("--calibrate", action="store_true", help="위치 확인용 눈금 라벨")
    ap.add_argument("--status", action="store_true", help="상태/배터리/펌웨어만 확인")
    ap.add_argument("--dry-run", action="store_true", help="인쇄하지 않고 변환 이미지만 저장")
    ap.add_argument("--verbose", action="store_true", help="FF01/FF03 알림 출력")
    ap.add_argument("--variant", choices=["f1", "fe"], default="f1",
                    help="인쇄 시작/끝 명령: f1 = 10 FF F1 02/45 (P15), fe = 10 FF FE 01/45 (기본 %(default)s)")
    args = ap.parse_args()
    if args.head_px is None:
        args.head_px = X2_LABEL_W if args.protocol == "x2" else DEFAULT_HEAD_PX
    if args.offset_x is None:
        args.offset_x = X2_OFFSET_X if args.protocol == "x2" else 0
    if args.offset_y is None:
        args.offset_y = X2_OFFSET_Y if args.protocol == "x2" else 0

    job = None
    if args.calibrate or args.image:
        if args.calibrate:
            img = calibration_image(args.head_px, args.label_h_mm)
        else:
            from PIL import Image
            img = Image.open(args.image)
        bits, bpr, height = to_1bpp(img, args.head_px, args.offset_x, offset_y=args.offset_y)
        print(f"이미지 {img.width}x{img.height}px -> 헤드 {args.head_px}px ({bpr} 바이트/줄) x {height} 줄, "
              f"보정 x={args.offset_x} y={args.offset_y} 도트, 데이터 {len(bits)} 바이트")
        if args.dry_run:
            from PIL import Image
            out = Path("labels") / ("calibration_preview.png" if args.calibrate else f"{Path(args.image).stem}_1bpp.png")
            out.parent.mkdir(exist_ok=True)
            Image.frombytes("1", (bpr * 8, height), bytes(b ^ 0xFF for b in bits)).save(out)
            print(f"미리보기 저장(인쇄 안 함): {out}")
            return 0
        if args.protocol == "x2":
            job = x2_job(cmd_raster(bits, bpr, height), args.density)
            print("명령 순서: X2 (1F 80 02 20 / 1F 70 02 DD / 1F C0 01 00 / 1F 11 51 / 이미지 / "
                  "1F 12 20 00 / 1F C0 01 01 / 1F 11 50)")
        else:
            enable, stop = (ENABLE_FE, STOP_FE) if args.variant == "fe" else (ENABLE, STOP)
            job = (cmd_thickness(args.thickness) + WAKEUP + enable + cmd_raster(bits, bpr, height)
                   + (FEED_100_DOTS if args.continuous else POSITION_TO_GAP) + stop)
            print(f"명령 순서: L11, 시작/끝 {enable.hex(' ')} / {stop.hex(' ')}")
    elif not args.status:
        ap.error("이미지, --calibrate, --status 중 하나가 필요합니다")

    if args.via == "com":
        return run_com(args, job)
    return asyncio.run(run(args, job))


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
