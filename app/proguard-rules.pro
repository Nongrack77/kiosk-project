# 스트림덱 키오스크 ProGuard 규칙
# 난독화를 켜지 않는 구성이므로 기본 규칙만 유지합니다.

# DeviceAdminReceiver 등 시스템이 리플렉션으로 부르는 컴포넌트 보호
-keep class com.company.streamdeckkiosk.KioskDeviceAdminReceiver { *; }
-keep class com.company.streamdeckkiosk.BootCompletedReceiver { *; }
-keep class com.company.streamdeckkiosk.GetProvisioningModeActivity { *; }
-keep class com.company.streamdeckkiosk.AdminPolicyComplianceActivity { *; }
