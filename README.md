# Kdind Kiosk (사내 태블릿 50대 배포판)

> 앱 라벨(홈 화면·설정에 보이는 이름): **Kdind Kiosk** · 앱 아이콘: KD Ind. 로고(흰 배경)

Android 태블릿을 **스트림덱(Elgato Stream Deck) 스타일 런처**로 바꿔, 등록한 앱만 쓰도록 잠그는 사내 전용 앱입니다.
플레이스토어에 올리지 않고 **QR 프로비저닝(Device Owner + Lock Task Mode)** 으로 50대를 일괄 세팅합니다.

| 항목 | 값 |
|---|---|
| 패키지명 | `com.company.streamdeckkiosk` |
| 관리자 컴포넌트 | `com.company.streamdeckkiosk/.KioskDeviceAdminReceiver` |
| minSdk / targetSdk / compileSdk | 26 / 34 / 34 |
| 언어 / 빌드 | Kotlin · Gradle Kotlin DSL (AGP 8.5.2, Gradle 8.7, JDK 17) |
| 서명 | 저장소 내 고정 키스토어 `app/keystore/kdind-signing.jks` (alias `kdind`) |
| 버전 | 1.1.1 (versionCode 11) |
| 초기 관리자 PIN | (초기 PIN은 사내 담당자 별도 전달 / 최초 진입 후 변경) |
| 화면 방향 | `fullSensor` (가로·세로 자동 회전) |
| 그리드 | 1×1 ~ 3×3 (행 1~3, 열 1~3 자유 조합) |

---

## 1. 무엇이 들어 있나

### 키오스크 기능
- **스트림덱 런처**: 행×열 그리드에 등록한 앱(또는 내장 AI 채팅) 타일 표시. 아이콘·이름·배경색 지정.
- **OS 레벨 잠금**: 홈 이동, 최근 앱, 상단바(알림창), 설정 진입, 앱 강제 종료·삭제 차단.
  - `startLockTask()` + `setLockTaskPackages()` + `setStatusBarDisabled(true)`
  - `DISALLOW_SAFE_BOOT`, `DISALLOW_FACTORY_RESET`, `DISALLOW_APPS_CONTROL`, `DISALLOW_UNINSTALL_APPS`
  - 이 앱을 영구 기본 홈(`addPersistentPreferredActivity`)으로 고정
- **관리자 히든 잠금 해제**: 화면 **오른쪽 위 모서리 80dp 이내를 3초 안에 5번 연속 터치** → PIN 입력 → 관리자 설정.
- **부팅 시 자동 실행**: `BootCompletedReceiver` (BOOT_COMPLETED / MY_PACKAGE_REPLACED).
- **무조작 자동 복귀**: 키오스크 화면을 벗어난 뒤 설정한 시간(기본 3분)이 지나면 자동 복귀.
- **플로팅 홈 버튼**: 허용 앱 위에 작은 원형 버튼. 끌어서 옮기고, 탭하면 키오스크로 복귀.
- **설정 JSON 내보내기/불러오기**: 50대 일괄 세팅용. PIN은 파일에 포함되지 않습니다.
- **화면 꺼짐 방지** 옵션.
- **계정 고정**: `DISALLOW_MODIFY_ACCOUNTS` 토글로 개인 계정 추가·회사 계정 삭제 차단.
- **일시 종료 안정화(v1.0.2)**: 홈 별칭 비활성화 반영(300ms) 후 기본 바탕화면을 명시적으로 찾아 이동 → 자기 자신이 다시 열리던 버그 수정. 일시 종료 상태는 앱을 다시 열어도 자동 해제되지 않습니다.
- **일시 종료 완전 수정(v1.0.3)**: `kioskSuspended` 를 **동기 `commit()`** 으로 즉시 디스크에 확정하고, 다른 홈 런처를 `MATCH_ALL` 로 찾아 **350ms 뒤** 이동합니다. 다른 런처가 없으면 **설정 화면으로 폴백**(자기 자신이 다시 열리지 않음). `MainActivity.onResume()` 은 일시 종료 상태에서 잠금 태스크·감시 서비스를 항상 풀고 다시 잠그지 않습니다.
- **일시 종료 → 설정 직접 이동(v1.0.4)**: `CATEGORY_HOME` 런처 탐색을 없애고 **`Settings.ACTION_SETTINGS` 를 직접 실행**합니다. 안드로이드 내부 더미 홈(FallbackHome)이 잡혀 2초간 검은 화면 뒤 다시 키오스크로 돌아오던 현상을 없앴습니다.
- **일시 종료 화면 복구(v1.0.4)**: `SystemUi.clearImmersive()` 로 상단 상태바·하단 홈/뒤로 내비게이션바를 즉시 되살립니다. 키오스크 메인 화면 상단 배너에 **`설정 앱 열기` / `키오스크 다시 시작`** 버튼을 두어(글씨 탭도 설정 열기) 1탭으로 설정에 가거나 다시 잠글 수 있습니다.
- **일시 종료 재시작 제거(v1.0.5)**: 일시 종료 때 `setHomeAliasEnabled(false)`·`finishAffinity()` 가 Home 태스크를 강제로 재생성해 **2초 검은 화면**이 뜨고 설정 화면 진입이 취소되던 원인을 없앴습니다. 홈 별칭은 켜 둔 채 `clearPackagePersistentPreferredActivities` 로 기본 홈 고정만 풀고, `stopLockTask()` IPC 를 **400ms** 기다린 뒤 `Settings.ACTION_SETTINGS` 를 열고 **`AdminActivity` 만 `finish()`** 합니다. 키오스크 화면(MainActivity)은 살아 있어 안내 배너와 상하단 바를 그대로 보여 줍니다.
- **일시 종료 LockTask 선해제·기본 런처 복구(v1.0.6)**: 일시 종료 때 **`setLockTaskPackages(admin, emptyArray())` 를 가장 먼저** 호출해 태스크 상태와 무관하게 OS 가 잠금 태스크를 강제로 끝내게 하고, `setLockTaskFeatures` 로 홈·최근 앱·알림·전원 메뉴를 기본값으로 되돌립니다. 이어서 `findStockLauncher()` 가 `MATCH_DISABLED_COMPONENTS` 로 찾은 **제조사 기본 런처**를 `enableSystemApp` 으로 다시 켜고 영구 기본 홈으로 고정한 뒤, 400ms 후 그 런처를 직접 실행합니다(`AdminActivity` 만 `finish()`). 기본 런처가 없을 때만 설정 화면으로 폴백합니다. `MainActivity.onResume()` 도 일시 종료 상태에서 잠금이 남아 있으면 `releaseKiosk()` 까지 불러 어떤 태스크에서도 다시 잠기지 않습니다.
- **Gemini API Key 헤더 전달 수정(v1.0.6)**: v1.0.5 까지 `sendGemini()` 가 첫 요청을 `postJson(url, emptyMap(), ...)` 로 보내 **API Key 가 전혀 전달되지 않았습니다**(`?key=` 도 없음). 이제 주소에 키를 노출하지 않고 **`x-goog-api-key` 헤더**(`GeminiEndpoints.authHeaders()`)로 보냅니다. 오류 본문에 키가 섞여 나와도 화면에 보이기 전에 `***` 로 가리는 처리는 그대로 유지됩니다(회귀 방지 단위 테스트 2건 추가).
- **키오스크 진단 팝업·와이파이 설정 직접 열기(v1.0.7)**: 일시 종료 뒤에도 홈·설정이 열리지 않는 기기에서 `adb` 없이 원인을 확인할 수 있게 관리자 설정의 `키오스크 제어` 영역에 **`키오스크 진단 / 와이파이 설정`** 버튼을 추가했습니다. 진단 팝업(`KioskPolicyManager.diagnose()`)은 Device Owner/기기 관리자 여부, 잠금 태스크 상태(`NONE`/`LOCKED`/`PINNED`), 잠금 태스크 허용 목록, 홈 별칭 상태, **`CATEGORY_HOME` 을 처리하는 모든 앱(비활성 포함)의 패키지·컴포넌트·활성 상태**, `ACTION_SETTINGS`·`ACTION_WIFI_SETTINGS` 해석 결과, 현재 켜진 사용자 제한 목록을 모노스페이스 텍스트로 보여 줍니다(길게 눌러 복사 가능). 팝업 버튼으로 **와이파이 설정 열기 / 설정 앱 열기 / 정책 해제 재시도**를 실행하고, 실패하면 예외 메시지를 토스트와 화면에 표시합니다. `releaseKioskWithReport()` 는 정책 해제 8단계(`setLockTaskPackages` → `setLockTaskFeatures` → `setStatusBarDisabled` → `clearUserRestriction`(4종+계정) → `clearPackagePersistentPreferredActivities` → `enableSystemApp` → `addPersistentPreferredActivity` → `stopLockTask`)의 성공/실패·예외 메시지를 `✓`/`✗` 한 줄씩 돌려주며, 기존 `releaseKiosk(activity)` 는 이를 내부 호출합니다.
- **설정 앱 슬롯 실행 보강(v1.0.4)**: `AppLauncher` 가 `getLaunchIntentForPackage()` 실패 시 `Settings.ACTION_SETTINGS` 로 폴백해, 슬롯에 넣은 `설정` 앱이 열리지 않던 문제를 고쳤습니다.
- **기본 런처 오선택 수정(v1.0.8)**: `findStockLauncher()` 가 `MATCH_DISABLED_COMPONENTS` 결과의 첫 항목을 그대로 기본 런처로 골라, 삼성 태블릿에서 맨 앞에 오는 **비활성 더미**(`com.google.android.apps.restore/...StubLauncherActivity`)를 영구 기본 홈으로 고정하려다 실패하던 문제를 고쳤습니다. 선택 규칙을 순수 함수 `selectStockLauncher()` 로 분리해 ① 우리 앱·설정 앱·셋업/복원/프로비저닝/gms 패키지 제외, ② `activityInfo.enabled`·`applicationInfo.enabled`·`getComponentEnabledSetting`·`getApplicationEnabledSetting` 을 모두 반영한 **실제 활성 여부** 판정, ③ 활성 후보 중 `com.sec.android.app.launcher` → `easylauncher` → `com.android.launcher3` → `nexuslauncher` 순 우선, ④ 없으면 남은 활성 후보 첫 번째, ⑤ 활성 후보가 하나도 없을 때만 비활성 알려진 런처를 차선으로 사용합니다. 실기기 삼성 목록(StubLauncherActivity·PostEncryptionActivity 비활성, SecSetupWizard, One UI 홈 활성)을 그대로 넣은 단위 테스트 9건을 추가했습니다. 또 `정책 해제 결과` 팝업에 **`설정 앱 열기`** 버튼을 추가하고, `openSettingsScreen()` 이 `ACTION_SETTINGS` 실행에 실패하면 `com.android.settings` 실행 인텐트로 한 번 더 시도하도록 보강했습니다.
- **초기 설정 완료 보장·기존 기기 복구(v1.1.1)**: 실기기에서 `setSecureSetting("user_setup_complete", "1")` 이 `SecurityException: Device owners cannot update user_setup_complete` 로 거부되는 것을 확인했습니다. 원인은 QR 프로비저닝 중 `AdminPolicyComplianceActivity`·`KioskDeviceAdminReceiver` 가 `setResult(RESULT_OK)` 로 초기 설정 마법사에 정상 반환하지 않고 곧바로 `applyPolicies`(홈 가로채기)와 `MainActivity` 를 실행해, 마법사가 완료 플래그를 기록하지 못한 것이었습니다. 이제 두 곳은 정책을 걸지 않고 QR 번들(API Key·알림/업데이트 설정·추가 앱 설치)만 저장한 뒤 `setResult(RESULT_OK)` + `finish()` 로 마법사에 돌려주며, 마법사가 끝나 열린 홈(`MainActivity.onResume`)이 `enterKiosk` 로 잠금을 겁니다. `user_setup_complete`·`device_provisioned` 쓰기는 정책 적용·일시 종료 양쪽에서 제거했습니다(진단 팝업의 읽기 표시는 유지). 이미 배포된 기기는 공장 초기화 없이 `키오스크 진단` 팝업의 **`초기 설정 마저 끝내기 (SetupWizard)`** 버튼으로 복구합니다.
- **DLP 차단 메일 알림(v1.1.0)**: AI 채팅에서 금지 정보 전송이 차단되면 관리자가 지정한 사내 SMTP 서버로 알림 메일을 보냅니다(`SmtpAlertSender`, 외부 라이브러리 없이 `Socket` 으로 EHLO → MAIL FROM → RCPT TO(여러 명) → DATA → QUIT, 10초 타임아웃). 메일에는 발생 시각·태블릿 식별명·기기 일련번호(`Build.getSerial()` 실패 시 `unknown`)·모델명·AI 제공자·차단 규칙이 들어가고, 관리자가 켜면 질문 앞부분(최대 200자)도 함께 담깁니다. 발송은 별도 스레드라 서버가 느려도 채팅 화면은 막히지 않습니다.
- **자동 업데이트(v1.1.0)**: 앱을 켤 때(6시간 쿨다운) `apk/version.json` 을 확인해 `versionCode` 가 더 높으면 `apkUrl` APK를 내려받아 기존 `SilentApkInstaller`(PackageInstaller)로 무인 설치합니다. 관리자 설정의 **`지금 업데이트 확인`** 버튼으로 즉시 확인·설치할 수 있습니다(Device Owner 전용).
- **AI 채팅 입력창 포커스 유지(v1.0.8)**: 키보드가 올라올 때 대화창 자동 스크롤이 `ScrollView.fullScroll(View.FOCUS_DOWN)` 을 써서 **입력창의 포커스와 키보드를 빼앗던** 문제를 고쳤습니다. 이제 `scrollTo()` 로 스크롤 위치만 옮기고, `chatScroll` 은 포커스를 받지 않게(`focusable=false`) 두었으며, IME 인셋으로 루트 패딩이 바뀔 때 입력창 포커스가 풀렸으면 되돌려 줍니다.
- **QR 직후 회사 앱 무인 설치(v1.0.2)**: `extra_apk_urls`의 APK를 내려받아 Device Owner 권한으로 확인창 없이 설치(§4-5).
- **QR로 AI Key 자동 주입(v1.0.2)**: `claude_api_key` 등을 QR 번들로 전달해 기기에서만 암호화 저장.

### 내장 AI DLP 채팅
- **멀티 AI 프로필**: OpenAI 호환(OpenAI·Azure OpenAI·Ollama·vLLM), Google Gemini, Anthropic Claude를 프로필로 여러 개 만들고, 슬롯(버튼)마다 다른 AI를 배정할 수 있습니다. 프로필마다 Base URL·모델·API Key·시스템 프롬프트를 따로 설정합니다.
- **공통 DLP 정책**: 금지 키워드·정규식은 모든 AI 프로필에 공통 적용됩니다(한 번만 설정).
- **우회 방지 DLP**: 원문 검사 + NFKC 정규화·공백/구두점/Zero-width 제거 압축 검사 + 글자 사이 끼워넣기(`대.외.비`, `안O녕`) 검사.
- **파일·사진 첨부 원천 차단(기본값)**: 기본은 첨부 UI 자체가 없습니다. 관리자 설정에서 **‘파일·이미지 첨부 허용’** 을 켠 경우에만 첨부할 수 있습니다.
- **첨부 허용 시(v1.0.4)**: 입력줄 왼쪽 `+` 버튼 → 이미지·텍스트·PDF(**최대 4MB**) 선택. 텍스트 파일은 본문까지 **같은 DLP 검사**를 거쳐 통과해야 전송되고, 이미지·PDF는 로컬 검사가 불가능하므로 전송 전 안내 문구를 표시합니다. 전송 규격은 OpenAI(`image_url`/`file`), Gemini(`inline_data`), Claude(`image`/`document` base64 블록)에 맞춰 프로바이더별로 만듭니다.
- **기본 금지 키워드 확대(v1.0.4)**: 사내 보안 정책에 따라 기본 금지 키워드를 내장합니다(대외비·기밀 계열). 실제 목록은 관리자 설정 → DLP 규칙에서 확인·수정하세요.
- **전송 전 로컬 DLP**: 금지 키워드 + 정규식 검사 → 매칭 시 **API 호출 없이** 즉시 차단, 경고 표시, 감사 로그 기록(시각·규칙명만).
- **시스템 프롬프트 강제 고정**: 관리자만 설정, 모든 요청에 자동 포함, 사용자 화면 비노출.
- **API Key 보호**: Android Keystore(AES/GCM)로 암호화 저장, 사용자 화면에 표시하지 않음.
- **프로바이더별 브랜드 아이콘(v1.0.2)**: OpenAI(육각 매듭)·Gemini(4각 스파클)·Claude(12방향 선버스트) 벡터 아이콘을 슬롯·관리자 목록에 표시하고, 타일 배경에 맞춰 대비색으로 틴트합니다.
- **답변 길이 상한 선택(v1.0.3)**: 프로필마다 `짧게(512) / 기본(1024) / 길게(2048) / 아주 길게(4096)` 스피너로 `maxTokens`를 고릅니다. 다른 값이 저장돼 있으면 가장 가까운 선택지로 표시합니다.
- **실시간 웹 검색(v1.0.3)**: Claude는 `web_search_20250305` 툴(`max_uses: 3`), Gemini는 `google_search` 툴을 요청에 넣어 최신 정보로 답합니다(프로필별 끄기 가능). 읽기 타임아웃 60초.
- **Gemini 최신 모델·`AQ.` 키 지원(v1.0.5)**: 기본 모델을 `gemini-3.8-flash` 로 올리고, 기기에 저장된 퇴역 모델명(`gemini-2.0-flash`)은 읽을 때 자동 이관합니다. Vertex AI Express 키(`AQ.…`)를 AI Studio 주소로 보내 `API key not valid`/`API_KEY_SERVICE_BLOCKED` 가 나면 **`https://aiplatform.googleapis.com/v1/publishers/google/models/{model}:generateContent`** 로 1회 자동 폴백합니다(커스텀 프록시 주소는 제외). `contents` 의 모든 항목에 `role`(`user`/`model`)을 넣어 Vertex 규격도 만족합니다.
- **AI 채팅 키보드 대응(v1.0.3 / v1.0.8)**: 전체화면(`decorFitsSystemWindows=false`)에서도 IME 인셋을 루트 패딩으로 반영해 입력줄·대화창이 키보드 위로 올라오고, 대화 영역 크기가 바뀌면 포커스를 건드리지 않는 `scrollTo()` 로 마지막 메시지까지 내립니다(v1.0.8에서 입력창 포커스 유지).

### 검증된 상태 (v1.1.1)
- `:app:testDebugUnitTest` **74건 통과**(DLP 12 · AI 프로필/설정 15 · Gemini 11 · 설치/아이콘 10 · 기본 런처 선택 9 · SMTP 알림 6 · 자동 업데이트 6 · 알림·업데이트 설정 JSON 5), 실패·오류 0.
- `:app:assembleRelease` **빌드 성공**, APK `versionCode 11 · versionName 1.1.1` (compileSdk 34 / build-tools 34.0.0).
- `:app:lintDebug` **오류 0건**(경고 52건, 기존 스타일·Overdraw 경고).
- APK 서명 인증서: `CN=Kdind Kiosk` (SHA-256 `9ba9b27352c40de9dbeeacc30d0ec6cc6a8b62b3bba529c9ad92a2cb28ffc480`) — v1.0.2 이후와 같은 인증서라 이전 버전 위에 그대로 덮어 설치할 수 있습니다.
- `qr-provisioning/generate_qr.py` — API Key·추가 앱 URL·**알림/업데이트 설정**(`device_label`, `smtp_*`, `dlp_alert_enabled`, `update_check_url`)을 `PROVISIONING_ADMIN_EXTRAS_BUNDLE`로 주입.

---

## 2. 폴더 구조

```
streamdeck-kiosk/
├─ .github/workflows/build-apk.yml      # 푸시하면 APK 자동 빌드(+태그 릴리스)
├─ app/
│  ├─ build.gradle.kts
│  ├─ proguard-rules.pro
│  └─ src/main/
│     ├─ AndroidManifest.xml
│     ├─ java/com/company/streamdeckkiosk/
│     │  ├─ MainActivity.kt                 # 스트림덱 런처(홈 화면)
│     │  ├─ AdminActivity.kt                # 관리자 설정(PIN 후 진입)
│     │  ├─ AiDlpChatActivity.kt            # 내장 AI 채팅(DLP)
│     │  ├─ KioskApplication.kt
│     │  ├─ KioskDeviceAdminReceiver.kt     # Device Admin/Device Owner 리시버
│     │  ├─ GetProvisioningModeActivity.kt  # Android 12+ QR 1단계
│     │  ├─ AdminPolicyComplianceActivity.kt# Android 12+ QR 2단계(정책 적용)
│     │  ├─ BootCompletedReceiver.kt
│     │  ├─ ai/AiClient.kt                  # OpenAI호환·Gemini·Claude 호출
│     │  ├─ data/KioskConfig.kt             # 설정 모델 + JSON 직렬화
│     │  ├─ data/KioskPreferences.kt        # SharedPreferences
│     │  ├─ data/AiSettings.kt              # AI 프로필 목록 + 공통 DLP 설정 모델
│     │  ├─ data/SecretStore.kt             # Keystore 암호화(API Key)
│     │  ├─ data/DlpGuard.kt                # DLP 검사 + 감사 로그
│     │  ├─ data/InstalledApps.kt
│     │  ├─ install/SilentApkInstaller.kt    # QR 직후 회사 앱 무인 설치(HTML 폼 대응)
│     │  ├─ policy/KioskPolicyManager.kt    # Device Owner 정책 일괄 제어
│     │  ├─ service/KioskGuardService.kt    # 플로팅 홈 + 무조작 복귀
│     │  ├─ ui/TileGridView.kt, ui/PinDialog.kt
│     │  └─ util/…                          # 앱 실행, 색, 화면 상태, 시스템 UI
│     └─ src/test/java/…                    # DLP·AI 프로필 단위 테스트(JUnit)
│     └─ res/
│        ├─ layout/…                        # 메인·관리자·채팅·다이얼로그
│        ├─ values/…                        # strings(한국어)·colors·dimens·themes
│        ├─ drawable/, mipmap-anydpi-v26/
│        └─ xml/device_admin_receiver.xml, network_security_config.xml
│  ├─ keystore/kdind-signing.jks            # 고정 서명 키스토어(저장소 포함 · 업데이트 서명 일치)
├─ gradlew, gradlew.bat, gradle/wrapper/    # Gradle Wrapper(8.7)
├─ qr-provisioning/
│  ├─ generate_qr.py                        # QR 프로비저닝 생성기
│  ├─ provisioning_template.json            # 프로비저닝 JSON 템플릿
│  └─ requirements.txt
└─ README.md
```

---

## 3. 빌드

### 3-1. Android Studio
1. Android Studio(최신 Ladybug 이상)에서 이 폴더를 엽니다.
2. SDK 34가 없으면 안내에 따라 설치합니다(JDK 17 내장).
3. `Build → Build Bundle(s)/APK(s) → Build APK(s)`.

### 3-2. 명령줄
```bash
cd streamdeck-kiosk
./gradlew :app:assembleDebug
# 결과: app/build/outputs/apk/debug/app-debug.apk
```

### 3-3. 고정 서명 키스토어 (v1.0.2~)
v1.0.0·v1.0.1은 디버그 키와 외부 릴리스 키가 섞여 서명이 달라졌고, 그 때문에 업데이트 설치 시
`INSTALL_FAILED_UPDATE_INCOMPATIBLE`(서명 불일치)로 충돌이 났습니다. **v1.0.2부터는 저장소에 포함된
키스토어 하나로 debug·release APK를 모두 서명**하므로, 이후 버전은 공장 초기화 없이 덮어 설치할 수 있습니다.

```bash
# 이미 저장소에 들어 있음 (재생성 금지: 재생성하면 서명이 또 바뀝니다)
app/keystore/kdind-signing.jks   # alias kdind · RSA 2048 · validity 10000일
./gradlew :app:assembleRelease   # 결과: app/build/outputs/apk/release/app-release.apk
./gradlew :app:assembleDebug     # 디버그도 같은 인증서로 서명
```
- 비밀번호는 `app/build.gradle.kts`의 환경변수(`KIOSK_STORE_PASSWORD` / `KIOSK_KEY_ALIAS` /
  `KIOSK_KEY_PASSWORD`)로 주입하며, 실제 값은 **환경변수 또는 사내 금고에 별도 보관**합니다(README·소스에 적지 않습니다).
- **이 키스토어를 잃거나 재생성하면 서명이 바뀌어 업데이트가 불가능**해집니다(공장 초기화 후 재프로비저닝 필요).
  저장소와 함께 별도 백업(사내 금고)을 권장합니다.
- 키스토어 파일과 비밀번호가 저장소에 들어 있으므로 **저장소 접근 권한을 반드시 관리**하세요.

### 3-4. GitHub Actions로 APK 받기
1. 이 폴더를 **그대로 저장소 루트**로 GitHub에 올립니다(비공개 저장소 가능).
2. `main` 푸시 또는 Actions 탭 → `Build Kiosk APK` → `Run workflow`.
3. Artifacts의 `streamdeck-kiosk-apk`에서 APK를 내려받습니다.
4. **QR 배급용**: `v1.0.0` 같은 태그를 푸시하면 Release에 APK가 첨부되어 **로그인 없이 다운로드 가능한 URL**이 생깁니다.
   ```
   https://github.com/<ORG>/<REPO>/releases/download/v1.0.0/app-debug.apk
   ```
   (릴리스 서명을 쓰려면 저장소 Secrets에 `ANDROID_KEYSTORE_BASE64`, `KIOSK_STORE_PASSWORD`, `KIOSK_KEY_ALIAS`, `KIOSK_KEY_PASSWORD` 등록)
   ```bash
   base64 -w0 keystore/release.jks   # → ANDROID_KEYSTORE_BASE64 값
   ```

---

## 4. QR 프로비저닝 (50대 배포의 핵심)

### 4-1. 준비물
- APK가 올라간 **공개 다운로드 URL** (GitHub Release 자산이 가장 간단. 사내 웹서버도 가능)
- 태블릿이 접속할 **Wi-Fi SSID/비밀번호** (QR에 넣으면 초기 설정에서 자동 연결)
- `adb` 불필요

### 4-2. QR 생성
```bash
pip install -r qr-provisioning/requirements.txt
python3 qr-provisioning/generate_qr.py \
  --apk app/build/outputs/apk/release/app-release.apk \
  --url "https://github.com/<ORG>/<REPO>/releases/download/v1.0.0/app-release.apk" \
  --wifi-ssid "OFFICE-5G" --wifi-password "사내와이파이비번" \
  --out qr-provisioning/output
```
생성물:
- `qr-provisioning/output/provisioning.json` — 실제 QR에 들어가는 JSON
- `qr-provisioning/output/provisioning-qr.png` — 인쇄/화면 표시용 QR

스크립트가 자동으로 계산하는 값:
- **SHA-256(base64 URL-safe, 패딩 없음)** — 태블릿이 내려받은 APK 위변조를 검사
- 관리자 컴포넌트 이름, 시스템 앱 유지(`PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED: true`)

옵션: `--json-only`(QR 없이 JSON만), `--no-provisioning-mode`, `--wifi-hidden`, `--wifi-security NONE|WPA|WEP|EAP`.
프로비저닝과 동시에 AI API Key·회사 앱을 자동 주입/설치하려면 §4-5를 참고하세요.

### 4-3. 태블릿 세팅 (1대당 약 2~4분)
1. 태블릿을 **공장 초기화**합니다. (이미 다른 계정/앱이 설정된 기기는 반드시 초기화)
2. 초기 설정(환영) 화면에서 **같은 지점을 6번 탭** → QR 스캔 모드로 전환됩니다.
   - 안 되면: 환영 화면 아무 곳이나 6번 탭 → "QR 코드 스캔" 안내가 나옵니다.
3. 생성한 `provisioning-qr.png`를 스캔합니다.
4. 자동 진행: Wi-Fi 연결 → APK 다운로드·설치 → **Device Owner 지정 → 초기 설정 마법사 마무리** → 홈 화면. v1.1.1부터는 프로비저닝 단계에서 홈을 가로채지 않으므로 마법사가 정상 종료하며 `user_setup_complete=1` 을 직접 기록합니다.
   - 마법사가 끝나고 열린 홈이 **스트림덱 화면(Kdind Kiosk)** 이면 그대로 잠금이 걸립니다(`MainActivity.onResume` → `enterKiosk`). 제조사 기본 런처로 열리면 앱 서랍에서 `Kdind Kiosk` 를 한 번 열거나 기기를 재부팅하면 부팅 리시버가 키오스크를 띄워 잠금이 걸립니다.
5. 확인: 화면 오른쪽 위 5탭 → PIN 입력 → 맨 위에
   `기기 관리자(Device Owner): 설정됨` 이 보이면 성공입니다.

> QR 스캔 후 "알 수 없는 오류"가 나오면 ① APK URL이 로그인 없이 열리는지 ② APK를 다시 빌드해 QR을 재생성했는지(체크섬 불일치)를 확인하세요.
> Android 12 이상에서 진행이 멈추면 `provisioning_template.json`의 `android.app.extra.PROVISIONING_MODE` 항목을 지우고 다시 생성해 보세요(앱이 모드를 직접 반환합니다).

### 4-4. 50대 일괄 배포 절차(권장 순서)
1. **기준 태블릿 1대**를 QR로 프로비저닝합니다.
2. 관리자 모드에서 그리드·슬롯·옵션·AI 설정을 모두 마칩니다.
3. 관리자 설정 → `내보내기` → `streamdeck-kiosk-config-YYYYMMDD-HHmm.json` 저장.
   - AI API Key까지 함께 배포하려면 내보내기 대화상자의 **"API Key도 함께 내보내기"** 를 켭니다(평문 저장 경고 확인).
4. 나머지 49대는 **같은 QR**로 프로비저닝합니다(동일 APK → 기본 설정은 2×3 빈 그리드).
5. 각 기기에서 오른쪽 위 5탭 → PIN → `불러오기` → 3번의 JSON 선택 → `저장하고 키오스크 시작`.
   - API Key를 빼고 내보냈다면, 각 기기에서 AI Key만 다시 입력하면 됩니다.
6. 계정 고정이 필요하면 5번(§7) 절차를 기기별로 1회 수행합니다.

> 팁: PIN이 모든 기기에서 같으므로, 태블릿 담당자가 여러 대를 연속으로 세팅할 때 5탭→PIN→불러오기→시작 순서를 그대로 반복하면 됩니다.

---

### 4-5. QR로 설정 자동 주입 (v1.0.2~)
QR의 `PROVISIONING_ADMIN_EXTRAS_BUNDLE`로 앱에 값을 넘겨, 세팅 직후 자동 처리합니다.

```bash
python3 qr-provisioning/generate_qr.py \
  --apk app/build/outputs/apk/release/app-release.apk \
  --url "https://github.com/Nongrack77/kiosk-project/releases/download/v1.0.2/app-release.apk" \
  --claude-api-key "$CLAUDE_API_KEY" \
  --extra-apk-url "https://intranet.example.com/download/" \
  --wifi-ssid "OFFICE-5G" --wifi-password "사내와이파이비번" \
  --out qr-provisioning/output
```

| 옵션 | QR 번들 키 | 앱 동작 |
|---|---|---|
| `--claude-api-key` | `claude_api_key` | 시작 즉시 SecretStore(Keystore AES/GCM)에 암호화 저장 → Claude 타일이 바로 동작 |
| `--openai-api-key` / `--gemini-api-key` | `openai_api_key` / `gemini_api_key` | 같은 방식으로 각 프로필에 저장 |
| `--extra-apk-url URL` (반복 지정) | `extra_apk_urls` | 내려받아 **무인 설치**(아래 참고) |
| `--device-label` | `device_label` | 태블릿 식별명(메일·진단에 표시) |
| `--smtp-host` / `--smtp-port` | `smtp_host` / `smtp_port` | DLP 차단 알림 메일 서버·포트(기본 25) |
| `--smtp-from` / `--smtp-to` | `smtp_from` / `smtp_to` | 보내는 사람 / 받는 사람(쉼표로 여러 명) |
| `--dlp-alert-enabled` | `dlp_alert_enabled` | 차단 시 메일 알림을 **켠 상태**로 프로비저닝 |
| `--update-check-url` | `update_check_url` | 자동 업데이트 `version.json` 주소 변경 |

- 키는 **QR에만** 들어가고 앱 소스·APK·README·테스트에는 절대 넣지 않습니다.
- 메일 서버·주소도 앱 기본값이 **빈 문자열**이라, QR이나 관리자 화면에서 넣기 전에는 아무 곳으로도 보내지 않습니다.
- 생성된 `provisioning.json`·`provisioning-qr.png`에는 실제 키가 들어 있으니 공유·커밋하지 말고, 배포 후 삭제하세요.

#### 회사 앱 무인 자동 설치 (`--extra-apk-url`)
- 앱이 부팅/프로비저닝 직후 `extra_apk_urls`의 APK를 내려받아 `PackageInstaller.Session`으로
  **확인창 없이 설치**합니다(Device Owner 권한).
- 내려받는 URL이 APK 파일이 아니라 **HTML 다운로드 폼**이어도 됩니다.
  실제 예) `https://intranet.example.com/download/` (사내 보안 앱 설치 페이지, 약 6.06MB)
  1. Android User-Agent로 `GET` → HTML의 hidden `down_select` 토큰 추출
  2. 같은 쿠키 세션으로 `download.complete.php`에 `POST` → `302` → `application/vnd.android.package-archive` 스트림
  3. `PK\x03\x04` 시그니처 확인 후 세션 설치 → `STATUS_SUCCESS`까지 대기
- 설치에 실패한 URL은 대기 목록에 남아 **다음 부팅 때 한 번 더** 시도합니다.
- HTTPS URL만 허용하고, 최대 200MB·설치 대기 180초로 제한합니다.

---

## 5. 관리자 설정 사용법

| 기능 | 설명 |
|---|---|
| 진입 | 메인 화면 **오른쪽 위 모서리 5회 연속 터치**(3초 이내) → PIN 입력 |
| 그리드 | 행 1~3, 열 1~3 선택 → 칸 수(최대 9) 자동 조정 |
| 슬롯 | `앱` 버튼 → 목록 첫 항목이 **내장 AI 채팅(DLP)**, 그 아래가 설치된 앱 목록. `이름`(표시 이름), `색상`(14색 팔레트), `비우기` |
| 옵션 | 부팅 자동 실행 / 무조작 자동 복귀(분) / 플로팅 홈 버튼 / 화면 꺼짐 방지 |
| 계정 고정 | §7 참고 |
| AI 채팅 | §6 참고 |
| DLP 차단 알림 메일 | §6-8 — 태블릿 식별명·SMTP 주소·수신자 입력, `테스트 메일 발송` |
| 자동 업데이트 | §6-9 — `지금 업데이트 확인` |
| PIN 변경 | 숫자 6자리. **분실 시 복구 수단이 없으니** 변경 즉시 기록해 두세요 |
| 키오스크 시작 | 저장 후 잠금 태스크 재진입 |
| 일시 종료 | 잠금·정책을 모두 해제하고 **태블릿 기본 런처(바탕화면)** 으로 돌아갑니다(정비/점검용, v1.0.6). 기본 런처가 없는 기기에서만 설정 화면으로 빠지고, 상단바·내비게이션바가 바로 살아납니다. 키오스크 화면의 배너에서 `설정 앱 열기` / `키오스크 다시 시작` 을 누를 수 있습니다. 다시 잠그려면 앱 서랍에서 `Kdind Kiosk` 실행 → 우측 상단 5탭 → PIN → `저장하고 키오스크 시작` |
| 키오스크 진단 / 와이파이 설정(v1.0.7) | 관리자 설정 → `키오스크 제어` 의 해당 버튼으로 진단 보고서를 띄우고, 팝업에서 `와이파이 설정 열기` / `설정 앱 열기` / `정책 해제 재시도` / **`초기 설정 마저 끝내기 (SetupWizard)`**(v1.1.1) 를 실행합니다(§7 트러블슈팅) |

관리자 화면에 들어가면 잠금만 잠시 풀리고(상단바·설정 사용 가능) 정책은 유지됩니다. 화면을 닫고 메인으로 돌아오면 자동으로 다시 잠깁니다.

### 옵션별 유의사항
- **무조작 자동 복귀**는 안드로이드 정책상 다른 앱 내부의 터치를 직접 셀 수 없어, **"키오스크 화면을 벗어난 뒤 N분"** 기준으로 동작합니다. 공용 단말에서 N분 이상 앱을 쓰면 메인으로 돌아갈 수 있으니 값을 여유 있게(5~10분) 두세요. 백그라운드에서 화면을 띄우려면 **"다른 앱 위에 표시" 권한**이 필요합니다.
- **플로팅 홈 버튼**도 같은 권한이 필요합니다. 관리자 화면의 안내 버튼으로 권한 화면을 바로 열 수 있습니다.
- **화면 꺼짐 방지**는 키오스크 화면과 AI 채팅 화면에만 적용됩니다(다른 앱은 그 앱 설정을 따름).

---

## 6. 사내 AI 채팅(DLP) 설정

### 6-1. AI 프로필 만들기
관리자 설정 → `사내 AI 채팅 (DLP)` → **AI 프로필** 스피너에서 프로필 선택(기본 3개: `ChatGPT (OpenAI)`, `Gemini`, `Claude`) → 이름·프로바이더·Base URL·모델·API Key·시스템 프롬프트 입력 → `답변 길이 상한` 선택 → `AI 설정 저장`.
- `답변 길이 상한`: `짧게 (512 토큰)` / `기본 (1024 토큰)` / `길게 (2048 토큰)` / `아주 길게 (4096 토큰)` 중 선택합니다(프로필별).
- `실시간 웹 검색 사용 (Claude · Gemini)`: 켜면 Claude는 `web_search` 툴, Gemini는 `google_search` 툴로 서버측 검색을 수행합니다(OpenAI 호환 프로바이더는 영향 없음).
- `프로필 추가`로 원하는 만큼 늘리고, `프로필 삭제`로 줄입니다(최소 1개 유지, 삭제한 프로필의 API Key도 함께 지워집니다).
- 프로필을 바꾸면 이전 프로필의 입력 내용이 자동 저장됩니다.
- `연결 테스트`는 선택한 프로필로 실제 호출을 보냅니다.

### 6-2. 타일에 배치
관리자 설정 → 해당 슬롯 `앱` → 목록 위쪽 **`내장 AI · {프로필 이름}`** 중 하나를 선택 → (선택) 이름/색상 지정.
- 슬롯마다 다른 프로필을 배정할 수 있습니다(예: 1번 슬롯 Claude, 2번 슬롯 Gemini).
- 예전 단일 AI 설정에서 올라온 타일은 첫 번째 프로필을 사용합니다.
- 타일 아이콘은 배정된 프로필의 프로바이더를 따릅니다(v1.0.2): OpenAI=육각 매듭, Gemini=4각 스파클, Claude=12방향 선버스트.
  아이콘은 타일 배경색에 맞춰 자동 대비색으로 칠해집니다.

### 6-3. 프로바이더별 설정 예시

| 프로바이더 | Base URL | 모델명 | 비고 |
|---|---|---|---|
| OpenAI | `https://api.openai.com/v1` | `gpt-4o-mini` | `Authorization: Bearer <key>` |
| Azure OpenAI | `https://<리소스명>.openai.azure.com` | **배포(deployment) 이름** | 자동으로 `/openai/deployments/<모델>/chat/completions?api-version=2024-10-21` 구성, `api-key` 헤더 사용 |
| Ollama | `http://<OLLAMA-서버-IP>:11434/v1` | `llama3.1` | 사내망 HTTP 허용(§10) |
| vLLM | `http://<VLLM-서버-IP>:8000/v1` | 서버에 올린 모델명 | OpenAI 호환 |
| Google Gemini | `https://generativelanguage.googleapis.com/v1beta` | `gemini-3.8-flash` | `?key=` 방식 · Vertex Express(`AQ.`) 키는 `aiplatform.googleapis.com/v1/publishers/google` 로 자동 폴백 |
| Anthropic Claude | `https://api.anthropic.com/v1` | `claude-sonnet-5-5` | `x-api-key`, `anthropic-version: 2023-06-01` |

- 모델명은 각 프로바이더의 **현재 제공 모델명**으로 맞춰 주세요(모델은 수시로 바뀝니다).
- Claude 요청에는 `temperature`를 보내지 않습니다(신형 모델이 deprecated 오류를 내므로 v1.0.1에서 제거). OpenAI 호환·Gemini는 설정한 `temperature`를 그대로 사용합니다.
- `연결 테스트` 버튼으로 선택한 프로필의 실제 호출을 확인할 수 있습니다(테스트 문구도 DLP 검사를 통과해야 전송됩니다).

### 6-4. DLP 규칙 (모든 프로필 공통)
- **금지 키워드**: 쉼표로 구분. 기본값 `대외비, 기밀, 극비`.
- **금지 정규식**: 한 줄에 하나, **`이름=패턴`** 형식. 예:
  ```
  주민등록번호=\d{6}-?[1-4]\d{6}
  사내프로젝트=PRJ-\d{4}
  계좌번호=\d{3}-\d{2,6}-\d{4,6}
  ```
  - 잘못된 정규식은 저장이 거부됩니다(오류 안내).
  - 패턴만 입력하면 이름이 `정규식 1` 처럼 자동 지정됩니다.
- 기본 정규식 4종(주민등록번호·휴대폰번호·카드번호·사업자등록번호)이 미리 들어 있습니다.
- **우회 방지 3단계 검사**(v1.0.1):
  1. 원문 검사(대소문자 무시 키워드 + 정규식)
  2. 정규화 검사 — `NFKC`로 전각→반각 변환 후 공백·구두점·특수문자·Zero-width(`U+200B~U+200D`, `U+FEFF`) 제거한 문자열 검사 (`010 1234 5678`, `９００１０１-１２３４５６７` 차단)
  3. 끼워넣기 검사 — 2글자 이상 키워드를 `대.?외.?비` 형태로 압축 문자열에 매칭 (`대.외.비`, `대O외O비`, `기1밀` 차단)

### 6-5. 차단 동작
1. 사용자가 `보내기`를 누름
2. 로컬에서 키워드·정규식 검사 → 매칭 시 **API 호출 없이** 입력창을 비우고 경고 표시
3. `filesDir/dlp_audit.log`에 `시각 · 매칭 규칙명 · 길이` 기록 (내용은 저장하지 않음)
4. 관리자 설정 → `DLP 차단 기록 보기`에서 최근 30건 확인/삭제

### 6-6. 시스템 프롬프트
- 관리자 설정의 "시스템 프롬프트"가 **모든 요청에 강제로 포함**됩니다(사용자는 열람·수정 불가).
- 비워 두면 기본 프롬프트가 사용됩니다(개인정보 재출력 금지, 추측 표시, 대외비 문안 금지 등).
- 조직 규정(예: "우리 회사 제품 외 타사 비교 금지")을 여기에 넣어 두세요.

### 6-7. API Key 보관
- Keystore `AES/GCM/NoPadding`으로 암호화하여 SharedPreferences에 저장합니다. 설정 JSON에는 **기본적으로 포함되지 않습니다**.
- 화면에는 "저장됨/미설정" 상태만 표시되고 키 값은 다시 보여주지 않습니다. 바꿀 때만 새 키를 입력하세요.
- 프로필 id별로 따로 저장되므로 프로필마다 다른 키를 쓸 수 있습니다.
- `API Key 삭제` 버튼으로 선택한 프로필의 키를 즉시 제거할 수 있습니다.
- Keystore를 쓸 수 없는 예외 기기에서는 앱 전용 저장소에 평문 저장으로 자동 대체됩니다(로그 경고).

### 6-8. DLP 차단 알림 메일 (사내 SMTP · v1.1.0)
차단 사실을 관리자가 바로 알 수 있게, 차단이 일어나면 사내 SMTP 로 메일을 보냅니다.

1. 관리자 설정 → `DLP 차단 알림 메일` 에서 **태블릿 식별명**(예: `3층 회의실 A`), **SMTP 서버 주소·포트(기본 25)·보내는 사람·받는 사람(쉼표로 여러 명)** 을 입력합니다.
2. **`DLP 차단 시 메일 알림 보내기`** 를 켭니다(기본 꺼짐). 입력값은 즉시 저장됩니다.
3. **`테스트 메일 발송`** 으로 먼저 확인하세요. 결과(성공 주소 / 실패 이유)가 다이얼로그로 나옵니다.

- 메일 내용: 발생 시각 · 태블릿 식별명 · 기기 일련번호(`Build.getSerial()`, 실패 시 `unknown`) · 기기 모델 · AI 제공자 · 차단 규칙. `차단된 질문 일부도 메일에 담기` 를 켜면 질문 앞부분(공백 정리 후 **최대 200자**)까지 들어갑니다(기본 꺼짐).
- 제목은 RFC 2047(UTF-8 Base64), 본문은 `Content-Transfer-Encoding: base64` 라 한글이 깨지지 않습니다.
- 외부 라이브러리 없이 순수 `Socket` 으로 `EHLO`(실패 시 `HELO`) → `MAIL FROM` → `RCPT TO` → `DATA` → `QUIT` 를 수행하며, 연결·읽기 타임아웃은 10초입니다. **인증(AUTH)·TLS 는 지원하지 않으므로**, 인증이 필요 없는 사내 릴레이(IP 허용) 방식 SMTP 를 쓰거나 인증 없는 내부 포워더를 거쳐야 합니다.
- 발송은 별도 스레드에서 하고 실패해도 화면을 막지 않습니다(실패는 로그에만 남음).
- 서버 주소·주소 값은 앱에 **하드코딩되어 있지 않습니다**(기본값 모두 빈 문자열). 관리자 화면 입력 또는 QR `PROVISIONING_ADMIN_EXTRAS_BUNDLE` 로만 주입됩니다.

### 6-9. 자동 업데이트 (v1.1.0)
- 앱을 켜면 6시간에 한 번 `version.json` 을 확인하고, `versionCode` 가 현재(`BuildConfig.VERSION_CODE`)보다 높으면 `apkUrl` APK를 내려받아 **무인 설치**합니다(`SilentApkInstaller` → `PackageInstaller`). 설치에는 Device Owner 가 필요합니다.
- 관리자 설정 → `자동 업데이트` 에서 **`자동 업데이트 사용`** 토글과 **`version.json` 주소**를 바꿀 수 있고, **`지금 업데이트 확인`** 버튼으로 즉시 확인할 수 있습니다(새 버전이 있으면 설치 확인 다이얼로그).
- `version.json` 형식(저장소 `apk/version.json`):
  ```json
  { "versionCode": 11, "versionName": "1.1.1", "apkUrl": "https://raw.githubusercontent.com/Nongrack77/kiosk-project/main/apk/streamdeck-kiosk-release.apk" }
  ```
- 새 버전을 배포할 때는 ① `versionCode`·`versionName` 을 올려 빌드하고 ② 빌드된 `app-release.apk` 를 저장소 `apk/streamdeck-kiosk-release.apk` 에 올리고 ③ `apk/version.json` 의 `versionCode`·`versionName` 을 같이 올려 푸시하면, 태블릿이 다음 실행 때 스스로 업데이트합니다. APK 주소는 **https** 여야 합니다.

---

## 7. 회사 계정 고정 (계정 추가·삭제 차단)

`DISALLOW_MODIFY_ACCOUNTS`를 Device Owner 권한으로 켜고 끕니다. **기본값은 "차단"** 입니다.

### 회사 Google 계정을 새로 로그인해야 할 때
1. 오른쪽 위 5탭 → PIN → 관리자 설정
2. **`계정 추가·삭제 차단`** 스위치를 **끔** (즉시 해제됨, 상태 문구로 확인)
3. 홈으로 나가 `설정 → 계정 → 계정 추가 → Google` 에서 **회사 계정** 로그인
4. 관리자 설정으로 돌아와 스위치를 **켬**
5. `저장하고 키오스크 시작`

이후에는
- 개인 Google/삼성/기타 계정 **추가 불가**
- 회사 계정 **삭제 불가**(계정 삭제 메뉴 자체가 막힘)
- 관리자 모드에서 스위치를 끄면 다시 허용됩니다(권한: Device Owner).

> 초기 프로비저닝 단계에서 계정을 넣는 경우, 앱이 아직 정책을 걸기 전이므로 그대로 로그인해도 됩니다. 이미 계정이 세팅된 기기는 옵션을 켜 둔 채로 쓰면 됩니다.
> `계정 고정`은 **주 사용자 전체**에 적용됩니다. 업무 프로필(Work Profile) 분리 운영이 필요하면 별도 설계가 필요합니다.

---

## 8. 설정 JSON (백업·복제)

### 8-1. 예시
```json
{
  "version": 1,
  "grid": { "rows": 2, "cols": 3 },
  "tiles": [
    { "slot": 0, "type": "app", "package": "com.android.chrome", "label": "인트라넷", "color": "#FF1E6FD9" },
    { "slot": 1, "type": "ai_chat", "package": "", "label": "AI 챗", "color": "#FF17564A" },
    { "slot": 4, "type": "app", "package": "com.microsoft.teams", "label": "", "color": "#FF2B3245" }
  ],
  "options": {
    "bootAutostart": true,
    "idleReturnEnabled": false,
    "idleReturnMinutes": 3,
    "floatingHomeEnabled": true,
    "keepScreenOn": true,
    "blockAccountChanges": true,
    "deviceLabel": "3층 회의실 A",
    "dlpAlertEnabled": true,
    "smtpHost": "mail.example.com",
    "smtpPort": 25,
    "smtpFrom": "kiosk@example.com",
    "smtpTo": "security@example.com",
    "includePromptInAlert": false,
    "autoUpdateEnabled": true,
    "updateCheckUrl": "https://raw.githubusercontent.com/Nongrack77/kiosk-project/main/apk/version.json"
  },
  "ai": {
    "provider": "openai",
    "baseUrl": "https://api.openai.com/v1",
    "model": "gpt-4o-mini",
    "systemPrompt": "당신은 사내 업무를 돕는 AI 비서입니다…",
    "maxTokens": 1024,
    "temperature": 0.2,
    "keywords": ["대외비", "기밀", "극비"],
    "regexes": [
      { "name": "주민등록번호", "pattern": "\\d{6}-?[1-4]\\d{6}" }
    ]
  }
}
```

- `type`: `app`(설치 앱) 또는 `ai_chat`(내장 AI 채팅).
- `slot`: 0부터 시작하는 칸 번호(행 우선: 0,1,2 / 3,4,5 …).
- `label`이 비면 앱 이름(또는 `사내 AI 채팅`)을 사용합니다.
- **API Key는 기본적으로 내보내지 않습니다.** 포함해서 내보내면 `ai.apiKey`가 평문으로 들어갑니다(배포 후 파일 삭제 권장).
- 불러오기에서 `apiKey`가 비어 있으면 **기기에 저장된 기존 키를 유지**합니다.
- PIN, 감사 로그, 대화 내용은 JSON에 포함되지 않습니다.

---

## 9. 동작 원리와 한계 (운영 전에 꼭 확인)

- **Device Owner + Lock Task**: 잠금 태스크 중에는 홈/최근 앱/상단바/전원 메뉴(Android 9+)가 시스템에서 차단됩니다. Device Owner가 아니면 이 잠금은 동작하지 않습니다(일반 APK 설치 시 런처+전체화면 수준).
- **홈 앱 고정**: 정책 적용 시 홈 인텐트 필터를 가진 별칭(`.HomeAlias`)을 켜고 이 별칭을 영구 기본 홈으로 지정합니다. 부팅 후 시스템이 자동으로 이 앱을 띄웁니다.
- **일시 종료(v1.0.6)**: `kioskSuspended=true` 를 **동기 커밋**으로 디스크에 확정한 뒤,
  `setLockTaskPackages(admin, emptyArray())` → `setLockTaskFeatures(홈·최근 앱·알림·시스템 정보·전원 메뉴)` →
  상단바·사용자 제한 해제 → 우리 앱의 영구 기본 홈 해제 → `findStockLauncher()` 로 찾은 **기본 런처를
  `enableSystemApp` 으로 재활성화하고 영구 기본 홈으로 고정** → `stopLockTask()` 순서로 풉니다.
  `stopLockTask()` 는 포커스가 없는 태스크에서는 무시되므로 **허용 목록 선해제**가 핵심입니다
  (IPC 반영을 위해 400ms 기다린 뒤 기본 런처를 직접 실행하고 `AdminActivity` 만 닫습니다).
  기본 런처가 없으면 설정 화면으로 폴백합니다. `MainActivity.onResume()` 은 일시 종료 상태에서
  잠금이 남아 있으면 `releaseKiosk()` 까지 호출해 어떤 경로로 들어와도 다시 잠기지 않습니다.
- **일시 종료 상태 유지**: 일시 종료 중에는 앱을 앱 서랍에서 다시 열어도 자동으로 잠그지 않습니다
  (재개는 관리자 설정의 `저장하고 키오스크 시작`으로만). 그래서 점검 중 실수로 다시 잠기는 일이 없습니다.
- **업데이트 서명 일치(v1.0.2~)**: v1.0.2부터 debug·release 모두 고정 키스토어로 서명하므로,
  같은 서명의 새 APK를 덮어 설치할 수 있습니다(v1.0.0/1.0.1 → v1.0.2는 서명이 달라 1회 초기화 필요).
- **강제 종료·삭제**: `DISALLOW_APPS_CONTROL`/`DISALLOW_UNINSTALL_APPS`로 설정에서 앱 제어를 막습니다. 배터리 방전·강제 재부팅 후에도 부팅 리시버와 홈 고정으로 자동 복귀합니다.
- **여전히 막을 수 없는 것**(OS 정책 한계):
  - 복구 모드(Recovery)에서의 공장 초기화
  - USB 디버깅(개발자 옵션) 활성화 — 필요 시 `DISALLOW_DEBUGGING_FEATURES`를 정책에 추가로 넣을 수 있습니다
  - 기기 강제 종료(전원 버튼을 10초 이상 누르기, 배터리 분리) — 다시 켜면 부팅 후 자동 복귀합니다
  - 제조사별 커스텀 단축키/제스처
- **전원 메뉴**: `LOCK_TASK_FEATURE_NONE`으로 잠금 태스크 중 전원 메뉴(길게 눌러 나오는 메뉴)·키가드까지 막힙니다. 기기가 멈추면 하드 리부트(전원 10초)로만 재시작할 수 있습니다.
- **잠금 해제(키가드) 없음**: 잠금 태스크 중에는 잠금 화면이 뜨지 않습니다. 화면이 꺼지지 않도록 `화면 꺼짐 방지` 옵션을 켜 두는 것을 권장합니다.
- **Device Owner 해제**: 일반 설정에서 해제할 수 없습니다(의도된 동작). 해제·재배포는 공장 초기화 후 QR 재프로비저닝으로 진행합니다.
- **화면 회전**: `fullSensor`라 가로/세로 모두 지원하며, 회전 시 액티비티를 재생성하지 않고 그리드를 다시 계산합니다.
- **네트워크**: AI 호출을 위해 `INTERNET` 권한과 `network_security_config`(사내 HTTP 허용)를 사용합니다. 외부 SaaS는 HTTPS로 통신합니다.

---

## 10. 트러블슈팅

| 증상 | 확인 |
|---|---|
| QR 스캔 후 "알 수 없는 오류" | APK URL이 로그인 없이 열리는지, QR을 **현재 APK로 다시 생성**했는지(체크섬 불일치), URL이 https인지 |
| 프로비저닝은 됐는데 키오스크가 안 뜸 | 관리자 화면에서 Device Owner 표시 확인, 홈 앱 고정 여부, 배터리 최적화 예외 |
| 타일을 눌러도 앱이 안 열림 | 앱이 실제 설치되어 있는지, 관리자에서 앱을 다시 선택(잠금 태스크 허용 목록 자동 갱신) |
| 상단바가 내려감 / 홈으로 나감 | Device Owner가 아님 → QR 프로비저닝 필요 |
| 플로팅 버튼이 안 보임 | "다른 앱 위에 표시" 권한 미허용, 알림 권한(Android 13+) 확인 |
| AI "연결 실패" | Base URL/모델명/키 확인, 사내 방화벽 아웃바운드 443, HTTP 엔드포인트면 §9 네트워크 설정 확인 |
| Gemini `API key not valid` / `API_KEY_SERVICE_BLOCKED` | 키가 `AQ.` 로 시작하는 **Vertex AI Express 키**인지 확인. v1.0.5는 기본 주소 실패 시 `aiplatform.googleapis.com/v1/publishers/google` 로 자동 재시도합니다. 커스텀 프록시 주소를 직접 넣었다면 자동 폴백하지 않습니다 |
| Gemini `401 UNAUTHENTICATED` / 키가 전달되지 않음 | v1.0.6 이상인지 확인(v1.0.5 까지는 `generateContent` 요청에 키가 빠져 있었음). v1.0.6 은 `x-goog-api-key` 헤더로 보냅니다. 관리자 화면의 `연결 테스트` 로 바로 확인할 수 있습니다 |
| Gemini `models/gemini-2.0-flash is no longer available` | v1.0.5 이상인지 확인(기본 모델 `gemini-3.8-flash`, 저장된 퇴역 모델명 자동 이관). 관리자 화면에서 모델명을 직접 바꿔 넣었다면 `gemini-3.8-flash` 로 수정 |
| AI가 계속 차단됨 | 키워드(기본 `대외비/기밀/극비`)·정규식 확인, `DLP 차단 기록 보기`로 규칙명 확인 |
| JSON 불러오기 실패 | `version`, `grid`, `tiles` 형식 확인(§8), 파일이 UTF-8 JSON인지 |
| PIN을 잊음 | 앱 데이터 초기화 필요 → Device Owner 기기는 공장 초기화 후 재프로비저닝. **변경 즉시 기록 필수** |
| 일시 종료 후 다시 잠그기 | 앱 서랍에서 `Kdind Kiosk` 실행 → 우측 상단 5탭 → PIN → `저장하고 키오스크 시작` (v1.0.2부터 앱 실행만으로는 자동 잠금되지 않음) |
| 일시 종료 후에도 화면이 검게 변하며 앱이 다시 뜸 | v1.0.6 이상인지 확인(홈 별칭을 끄지 않고, 허용 목록 선해제 + `setLockTaskFeatures` 복원 후 400ms 뒤 기본 런처를 열고 `AdminActivity` 만 닫음). 기기에 다른 홈 런처가 없으면 설정 화면으로 빠집니다 |
| 설정 앱이 '초기 설정 중'처럼 보이고 상단바·일부 항목이 숨겨짐 | `키오스크 진단` 팝업의 `user_setup_complete` 가 0 인지 확인. v1.1.1 이상이면 팝업의 **`초기 설정 마저 끝내기 (SetupWizard)`** 를 눌러 초기 설정을 마저 끝냅니다(공장 초기화 불필요). 마친 뒤 홈에서 앱 실행 → 우측 상단 5탭 → PIN → `저장하고 키오스크 시작` |
| 로그에 `Device owners cannot update user_setup_complete` | v1.1.0 이하입니다. 그 버전은 Device Owner 가 쓸 수 없는 secure 설정을 직접 쓰려 했습니다. v1.1.1 이상으로 올리면 그 호출이 없어지고, 초기 설정은 마법사가 정상 종료하며 기록합니다 |
| 일시 종료했는데 잠금이 남아 상태바·홈 버튼이 안 됨 | v1.0.6 이상인지 확인(`setLockTaskPackages(emptyArray())` 선호출 · `MainActivity.onResume()` 에서 `releaseKiosk()` 까지 호출). 그래도 남으면 관리자 설정에서 `일시 종료` 를 한 번 더 실행 |
| 일시 종료 후 바탕화면이 안 뜨고 설정만 열림 | `findStockLauncher()` 가 기본 런처를 못 찾은 경우. 기기에 제조사 런처(One UI 홈·Pixel 런처 등)가 살아 있는지 확인(비활성 상태여도 `MATCH_DISABLED_COMPONENTS` 로 잡혀 `enableSystemApp` 으로 다시 켭니다) |
| 일시 종료 때 삼성 기기에서 기본 홈·실행이 모두 실패 | v1.0.8 이상인지 확인. 비활성 더미(`com.google.android.apps.restore/...StubLauncherActivity`)를 기본 런처로 고르던 문제가 고쳐졌습니다. `키오스크 진단` 팝업의 홈 앱 후보 목록에서 `com.sec.android.app.launcher` 가 `ENABLED` 인지 확인하세요 |
| 일시 종료 후 홈·설정·와이파이가 안 열림(Wi-Fi 설정조차 못 들어감) | v1.0.7 이상에서 관리자 설정 → `키오스크 제어` → **`키오스크 진단 / 와이파이 설정`**. 진단 팝업에서 홈 앱 후보·잠금 태스크 상태·켜진 사용자 제한을 확인하고, 팝업의 `와이파이 설정 열기`/`설정 앱 열기`로 바로 들어가거나 `정책 해제 재시도`로 `✗` 로 실패한 단계의 예외 메시지를 확인하세요 |
| 업데이트 설치가 "서명이 다르다"며 실패 | v1.0.1 이하가 설치된 기기 → 공장 초기화 후 v1.0.2 QR로 재프로비저닝. v1.0.2 이후끼리는 덮어 설치 가능 |
| 회사 앱이 자동 설치되지 않음 | QR 번들 `extra_apk_urls` 확인, 기기 인터넷 연결, `adb logcat -s SilentApkInstaller` 로그 확인(다음 부팅 때 자동 재시도) |

---

## 11. 보안 체크리스트

- [ ] 초기 PIN을 **배포 전에 변경**하고, 기록을 사내 금고에 보관
- [ ] 고정 키스토어 `app/keystore/kdind-signing.jks`를 **별도 백업**(분실·재생성 시 업데이트 불가)
- [ ] 키스토어·비밀번호가 저장소에 있으므로 **저장소 접근 권한**(공개/비공개, 협업자) 관리
- [ ] AI API Key는 **JSON에 넣지 않고** 기기에서 직접 입력(불가피하면 배포 후 JSON 삭제)
- [ ] `API Key도 함께 내보내기` 파일은 암호화 보관, 전송 금지
- [ ] 사내 AI 엔드포인트는 가능하면 HTTPS 사용
- [ ] 시스템 프롬프트·DLP 규칙을 조직 규정에 맞게 검토(개인정보, 대외비, 사내 코드명)
- [ ] `DLP 차단 기록`을 주기적으로 점검(반복 차단은 교육/규칙 조정 신호)
- [ ] 관리자 계정 고정(`blockAccountChanges`)을 초기 로그인 후 **켜 두기**
- [ ] `DLP 차단 알림 메일` 의 받는 사람·서버 주소를 조직 규정에 맞게 설정(질문 일부 포함은 기본 꺼짐 유지 권장)
- [ ] 자동 업데이트 `version.json`·APK를 올리는 저장소는 **비공개** 유지(누구나 다른 APK로 바꿔치기하지 못하게)
- [ ] 분기별 1회, 1대를 샘플로 잠금 해제 시도(홈·상단바·설정·강제종료) 점검

---

## 12. 자주 쓰는 명령

```bash
# 디버그 빌드
./gradlew :app:assembleDebug

# 릴리스 빌드(저장소 내 고정 키스토어 사용)
./gradlew :app:assembleRelease

# 코드 검사
./gradlew :app:lintDebug

# QR 생성 (Wi-Fi 포함)
python3 qr-provisioning/generate_qr.py --apk app/build/outputs/apk/release/app-release.apk \
  --url "https://example.com/apk/app-release.apk" \
  --wifi-ssid "OFFICE-5G" --wifi-password "********" --out qr-provisioning/output

# APK 체크섬만 확인
python3 - <<'PY'
import base64,hashlib
print(base64.urlsafe_b64encode(hashlib.sha256(open('app/build/outputs/apk/debug/app-debug.apk','rb').read()).digest()).decode().rstrip('='))
PY
```
