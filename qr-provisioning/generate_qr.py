#!/usr/bin/env python3
"""Android Enterprise QR 프로비저닝 코드 생성기.

APK 파일의 SHA-256 체크섬을 자동 계산해, 태블릿 초기 설정 화면에서 스캔할
QR 코드(PNG)와 프로비저닝 JSON을 만든다.

사용 예)
  # 가장 단순한 형태 (APK + 다운로드 URL)
  python3 generate_qr.py --apk ../app/build/outputs/apk/debug/app-debug.apk \
      --url https://github.com/company/kiosk/releases/download/v1.0.0/app-debug.apk

  # 사내 Wi-Fi 정보까지 넣기
  python3 generate_qr.py --apk app-release.apk \
      --url https://intranet.example.com/apk/streamdeck-kiosk.apk \
      --wifi-ssid "OFFICE-5G" --wifi-password "company-wifi-pw"

생성물: <출력폴더>/provisioning.json, <출력폴더>/provisioning-qr.png
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
import sys
from pathlib import Path

DEFAULT_COMPONENT = "com.company.streamdeckkiosk/.KioskDeviceAdminReceiver"
DEFAULT_TEMPLATE = Path(__file__).with_name("provisioning_template.json")
WIFI_KEYS = (
    "android.app.extra.PROVISIONING_WIFI_SSID",
    "android.app.extra.PROVISIONING_WIFI_PASSWORD",
    "android.app.extra.PROVISIONING_WIFI_SECURITY_TYPE",
    "android.app.extra.PROVISIONING_WIFI_HIDDEN",
)
# QR에서 반드시 진짜 boolean 이어야 하는 항목
BOOLEAN_KEYS = (
    "android.app.extra.PROVISIONING_WIFI_HIDDEN",
    "android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED",
    "android.app.extra.PROVISIONING_SKIP_ENCRYPTION",
    "android.app.extra.PROVISIONING_SKIP_EDUCATION_SCREENS",
    "android.app.extra.PROVISIONING_USE_MOBILE_DATA",
)


def sha256_base64url(path: Path) -> str:
    """APK의 SHA-256을 URL-safe base64(패딩 없음)로 돌려준다. Android가 요구하는 형식."""
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return base64.urlsafe_b64encode(digest.digest()).decode("ascii").rstrip("=")


def build_payload(args: argparse.Namespace) -> dict:
    apk = Path(args.apk).expanduser()
    if not apk.is_file():
        sys.exit(f"[오류] APK 파일을 찾을 수 없습니다: {apk}")

    if not (args.url.startswith("http://") or args.url.startswith("https://")):
        sys.exit("[오류] --url 은 http:// 또는 https:// 로 시작해야 합니다.")

    template_path = Path(args.template).expanduser()
    if not template_path.is_file():
        sys.exit(f"[오류] 템플릿 파일을 찾을 수 없습니다: {template_path}")

    template = json.loads(template_path.read_text(encoding="utf-8"))

    checksum = sha256_base64url(apk)
    wifi_hidden = "true" if args.wifi_hidden else "false"
    replacements = {
        "{{APK_URL}}": args.url,
        "{{APK_CHECKSUM}}": checksum,
        "{{COMPONENT_NAME}}": args.component,
        "{{WIFI_SSID}}": args.wifi_ssid or "",
        "{{WIFI_PASSWORD}}": args.wifi_password or "",
        "{{WIFI_SECURITY_TYPE}}": args.wifi_security or "WPA",
        "{{WIFI_HIDDEN}}": wifi_hidden,
    }

    payload: dict = {}
    for key, value in template.items():
        filled = value
        if isinstance(value, str):
            for token, replacement in replacements.items():
                filled = filled.replace(token, replacement)
        payload[key] = filled

    # 값이 비어 있는 항목은 QR에서 제거한다(예: Wi-Fi 미사용).
    if not args.wifi_ssid:
        for key in WIFI_KEYS:
            payload.pop(key, None)
    else:
        for key in WIFI_KEYS:
            if payload.get(key) in ("", None):
                payload.pop(key, None)

    if not args.provisioning_mode:
        payload.pop("android.app.extra.PROVISIONING_MODE", None)

    if not args.leave_system_apps:
        payload["android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED"] = False

    payload["android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME"] = args.component

    # 문자열로 치환된 boolean 값을 진짜 boolean 으로 되돌린다.
    for key in BOOLEAN_KEYS:
        if isinstance(payload.get(key), str):
            payload[key] = payload[key].strip().lower() == "true"

    return payload


def write_outputs(payload: dict, out_dir: Path, prefix: str, make_qr: bool) -> dict:
    out_dir.mkdir(parents=True, exist_ok=True)
    json_path = out_dir / f"{prefix}.json"
    text = json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
    json_path.write_text(json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    result = {"json": str(json_path), "png": None, "payload": text}

    if make_qr:
        try:
            import qrcode
        except ImportError:
            sys.exit(
                "[오류] qrcode 패키지가 필요합니다. `pip install -r requirements.txt` 를 실행하세요."
            )
        qr = qrcode.QRCode(
            version=None,
            error_correction=qrcode.constants.ERROR_CORRECT_M,
            box_size=10,
            border=3,
        )
        qr.add_data(text)
        qr.make(fit=True)
        image = qr.make_image(fill_color="black", back_color="white")
        png_path = out_dir / f"{prefix}-qr.png"
        image.save(png_path)
        result["png"] = str(png_path)

    return result


def main() -> None:
    parser = argparse.ArgumentParser(
        description="Android Enterprise QR 프로비저닝 코드(JSON + PNG) 생성",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog=__doc__,
    )
    parser.add_argument("--apk", required=True, help="Device Owner로 지정할 APK 파일 경로")
    parser.add_argument("--url", required=True, help="태블릿이 APK를 내려받을 URL (https 권장)")
    parser.add_argument("--out", default="output", help="출력 폴더 (기본: ./output)")
    parser.add_argument("--name", default="provisioning", help="출력 파일 이름 접두사")
    parser.add_argument("--template", default=str(DEFAULT_TEMPLATE), help="프로비저닝 JSON 템플릿 경로")
    parser.add_argument("--component", default=DEFAULT_COMPONENT, help="DPC 관리자 컴포넌트 이름")
    parser.add_argument("--wifi-ssid", default=None, help="프로비저닝 시 연결할 Wi-Fi SSID")
    parser.add_argument("--wifi-password", default=None, help="Wi-Fi 비밀번호")
    parser.add_argument(
        "--wifi-security",
        default="WPA",
        choices=["NONE", "WPA", "WEP", "EAP"],
        help="Wi-Fi 보안 방식 (기본: WPA)",
    )
    parser.add_argument("--wifi-hidden", action="store_true", help="숨은 SSID인 경우")
    parser.add_argument(
        "--no-provisioning-mode",
        dest="provisioning_mode",
        action="store_false",
        help="PROVISIONING_MODE 항목을 빼고 생성 (앱이 직접 모드를 반환하는 경우)",
    )
    parser.add_argument(
        "--no-leave-system-apps",
        dest="leave_system_apps",
        action="store_false",
        help="기본 시스템 앱을 남기지 않음 (권장하지 않음: 기존 앱 실행이 필요)",
    )
    parser.add_argument("--json-only", action="store_true", help="QR PNG 없이 JSON만 생성")
    parser.set_defaults(provisioning_mode=True, leave_system_apps=True)

    args = parser.parse_args()
    payload = build_payload(args)
    result = write_outputs(payload, Path(args.out), args.name, make_qr=not args.json_only)

    apk = Path(args.apk)
    print("=" * 68)
    print(" Android QR 프로비저닝 코드 생성 완료")
    print("=" * 68)
    print(f" APK            : {apk} ({apk.stat().st_size / (1024 * 1024):.2f} MB)")
    print(f" SHA-256(base64): {payload['android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_CHECKSUM']}")
    print(f" 관리자 컴포넌트  : {payload['android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME']}")
    print(f" JSON           : {result['json']}")
    if result["png"]:
        print(f" QR 이미지       : {result['png']}")
    print("-" * 68)
    print(" 태블릿에서: 초기 설정 화면 6번 탭 → QR 스캔")
    if not args.wifi_ssid:
        print(" (Wi-Fi 정보 없이 생성했습니다. 태블릿이 유선/이미 연결된 상태여야 합니다.)")
    print("=" * 68)


if __name__ == "__main__":
    main()
