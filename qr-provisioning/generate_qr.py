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

  # 프로비저닝과 동시에 Claude API Key를 기기에 주입하기(QR에만 들어가고 앱/저장소에는 없음)
  python3 generate_qr.py --apk app-release.apk --url https://example.com/app-release.apk \
      --claude-api-key "$CLAUDE_API_KEY" --wifi-ssid "OFFICE-5G" --wifi-password "***"

  # 프로비저닝 직후 회사 앱을 무인 설치(여러 개면 --extra-apk-url 을 반복)
  python3 generate_qr.py --apk app-release.apk --url https://example.com/app-release.apk \
      --extra-apk-url https://koreadefenseindustry.co.kr/download/

생성물: <출력폴더>/provisioning.json, <출력폴더>/provisioning-qr.png

⚠ --*-api-key 를 쓰면 JSON·QR에 실제 키가 들어갑니다. 생성물은 공유·커밋하지 말고,
   인쇄/배포가 끝나면 안전하게 삭제하세요.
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
# QR 관리자 번들(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE) 키
ADMIN_EXTRAS_KEY = "android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE"
# CLI 옵션 이름 → 관리자 번들 안의 키(앱의 AdminPolicyComplianceActivity 가 읽는 이름)
ADMIN_API_KEY_OPTIONS = (
    ("claude_api_key", "claude_api_key"),
    ("openai_api_key", "openai_api_key"),
    ("gemini_api_key", "gemini_api_key"),
)
# 프로비저닝 직후 무인 설치할 회사 앱 APK URL 목록 키
ADMIN_EXTRA_APK_URLS_KEY = "extra_apk_urls"
# DLP 차단 메일 알림·자동 업데이트 설정 키(앱의 AdminPolicyComplianceActivity 가 읽는 이름)
ADMIN_ALERT_OPTION_KEYS = (
    "device_label",
    "smtp_host",
    "smtp_port",
    "smtp_from",
    "smtp_to",
    "update_check_url",
)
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


def mask_secret(value: str) -> str:
    """로그·화면 출력용으로 키를 가린다(앞 3자·뒤 4자만)."""
    if len(value) <= 8:
        return "*" * len(value)
    return f"{value[:3]}…{value[-4:]}"


def admin_extras_from_args(args: argparse.Namespace) -> dict:
    """--*-api-key·--extra-apk-url 로 받은 값을 관리자 번들 dict 로 모은다(빈 값은 버린다)."""
    extras = {}
    for option_key, bundle_key in ADMIN_API_KEY_OPTIONS:
        value = (getattr(args, option_key, None) or "").strip()
        if value:
            extras[bundle_key] = value

    apk_urls = [url.strip() for url in (getattr(args, "extra_apk_url", None) or []) if url.strip()]
    if apk_urls:
        extras[ADMIN_EXTRA_APK_URLS_KEY] = ",".join(dict.fromkeys(apk_urls))

    for key in ADMIN_ALERT_OPTION_KEYS:
        value = str(getattr(args, key, None) or "").strip()
        if value:
            extras[key] = value

    if getattr(args, "dlp_alert_enabled", None):
        extras["dlp_alert_enabled"] = "true"
    return extras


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

    # API Key는 QR 관리자 번들로 전달한다(앱이 SecretStore에 암호화 저장).
    admin_extras = admin_extras_from_args(args)
    if admin_extras:
        payload[ADMIN_EXTRAS_KEY] = admin_extras
    else:
        payload.pop(ADMIN_EXTRAS_KEY, None)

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
        "--claude-api-key",
        default=None,
        help="프로비저닝 시 기기에 주입할 Anthropic Claude API Key (QR에만 포함)",
    )
    parser.add_argument(
        "--openai-api-key",
        default=None,
        help="프로비저닝 시 기기에 주입할 OpenAI API Key (선택)",
    )
    parser.add_argument(
        "--gemini-api-key",
        default=None,
        help="프로비저닝 시 기기에 주입할 Google Gemini API Key (선택)",
    )
    parser.add_argument(
        "--extra-apk-url",
        action="append",
        default=None,
        metavar="URL",
        help="프로비저닝 직후 무인 설치할 회사 앱 APK URL (여러 번 지정 가능)",
    )
    parser.add_argument("--device-label", default=None, help="태블릿 식별명 (예: 3층 회의실 A)")
    parser.add_argument("--smtp-host", default=None, help="DLP 차단 알림용 SMTP 서버 주소")
    parser.add_argument("--smtp-port", default=None, help="SMTP 포트 (기본 25)")
    parser.add_argument("--smtp-from", default=None, help="보내는 사람 메일 주소")
    parser.add_argument("--smtp-to", default=None, help="받는 사람 메일 주소 (쉼표로 여러 명)")
    parser.add_argument(
        "--dlp-alert-enabled",
        action="store_true",
        default=None,
        help="DLP 차단 시 메일 알림을 켠 상태로 프로비저닝",
    )
    parser.add_argument("--update-check-url", default=None, help="자동 업데이트 version.json 주소")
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

    admin_extras = admin_extras_from_args(args)
    if admin_extras:
        parts = []
        has_secret = False
        for option_key, _bundle_key in ADMIN_API_KEY_OPTIONS:
            value = admin_extras.get(option_key)
            if value:
                parts.append(f"{option_key}={mask_secret(value)}")
                has_secret = True
        apk_urls = admin_extras.get(ADMIN_EXTRA_APK_URLS_KEY)
        if apk_urls:
            parts.append(f"extra_apk_urls={apk_urls}")
        for key in ADMIN_ALERT_OPTION_KEYS + ("dlp_alert_enabled",):
            if admin_extras.get(key):
                parts.append(f"{key}={admin_extras[key]}")
        print(f" 관리자 번들    : {', '.join(parts)}")
        if has_secret:
            print(" ⚠ QR·JSON에 실제 API Key가 들어 있습니다. 공유·커밋 금지, 배포 후 삭제하세요.")
    print("-" * 68)
    print(" 태블릿에서: 초기 설정 화면 6번 탭 → QR 스캔")
    if not args.wifi_ssid:
        print(" (Wi-Fi 정보 없이 생성했습니다. 태블릿이 유선/이미 연결된 상태여야 합니다.)")
    print("=" * 68)


if __name__ == "__main__":
    main()
