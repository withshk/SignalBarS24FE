# 신호바 S24FE (SignalBarS24FE)

Samsung Galaxy S24 FE (One UI 9.0)용 상태바 신호 오버레이 앱입니다.

## 다운로드 (APK)

- **최신 버전 바로 받기 (`v2.1.0`):**  
  https://github.com/withshk/SignalBarS24FE/releases/latest/download/SignalBarS24FE.apk
- **릴리즈 페이지:**  
  https://github.com/withshk/SignalBarS24FE/releases/latest

## 주요 기능

- Samsung `com.android.systemui` / `com.samsung.android.nfc` 네이티브 벡터 아이콘을 런타임 로드하여 실제 One UI 상태바와 1:1 동일한 크기·정렬·모양 구현 (5G / LTE / 데이터 화살표 / 4칸 안테나)
- `Settings.Secure.icon_blacklist`로 기존 중복 아이콘 및 "제한구역 서비스" 문구 숨김
- 120Hz `Choreographer` + 병렬 접근성 트래커로 더보기 창 열기/닫기 및 잠금화면 스와이프와 실시간 동기화
- 화면 꺼짐(AOD) 시 은은한 밝기(55%) 유지 및 화면 켜짐 시 즉시 100% 복원

## 최초 설치 시 권한 설정 (ADB 1회)

기존 시스템 아이콘 및 제한구역 서비스 숨김을 위해 최초 1회 권한 부여가 필요합니다:

```bash
adb shell pm grant com.s24fe.signalbar android.permission.WRITE_SECURE_SETTINGS
```

그 후 **설정 → 접근성 → 설치된 앱 → 신호바 S24FE**를 켜면 동작합니다.
