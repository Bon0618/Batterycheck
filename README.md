# 배터리 체크 (Battery Check)

**어떤 앱이, 언제, 어떤 상황에서 배터리를 얼마나 썼는지** 알려 주는 안드로이드 앱입니다.

예) *"19시~20시 레이싱 게임 1시간 사용 — CPU 평균 54%, GPU 75%, 밝기 85%, Wi-Fi —
총 622 mAh(배터리 13.8%) 소모: CPU 232 / GPU 220 / 화면 148 / 네트워크 5 / 기타 18 mAh"*

| 마지막 충전 이후 | 일간 | 주간 | 월간 | 앱 상세 (원인 분석) |
|---|---|---|---|---|
| ![](docs/screenshots/report_since_charge.png) | ![](docs/screenshots/report_day.png) | ![](docs/screenshots/report_week.png) | ![](docs/screenshots/report_month.png) | ![](docs/screenshots/detail_chrome.png) |

(스크린샷은 테스트용 가짜 데이터로 렌더링한 화면입니다.)

## 기능

- **실시간**: 현재 소비 전력(mW)·방전 전류(mA)·앱·CPU·GPU·밝기·네트워크·배터리 온도
- **리포트 기간**: 상단에서 선택
  - **충전 이후**: 마지막으로 충전기를 뺀 뒤부터 지금까지. 평균 소모 속도(%/시간)와 남은 사용 시간 예상.
    지금 충전 중이면 직전 방전 구간을 보여 줌
  - **일간**: 24시간 막대 (시간 단위)
  - **주간**: 월~일 7일 막대, 하루 평균
  - **월간**: 날짜별 막대, 하루 평균
  - 막대를 누르면 그 시간/날짜의 앱별 소모만 보기, ◀ ▶ 로 이전·다음 기간 이동
- **앱별 소모**: 사용 시간, mAh / 배터리 %, 평균 CPU·GPU·밝기, 네트워크 종류
- **앱 상세**
  - 구성 요소별(CPU / GPU / 화면 / 네트워크 / 시스템·기타) 소모량
  - **네트워크 종류별**(Wi-Fi vs 모바일 데이터) 사용 시간·소모·시간당 소모
  - **밝기 구간별**(0~25 / 25~50 / 50~75 / 75~100%) 사용 시간·소모·시간당 소모
  - 사용 세션 목록 (몇 시부터 몇 시까지, 그때의 조건과 소모량)
  - 원인 분석 문장 (예: "모바일 데이터 사용 시 시간당 소모가 Wi-Fi보다 1.3배 많았습니다")
- **화면 꺼짐(대기·백그라운드)** 소모도 따로 집계, 충전 중 구간은 제외

## 측정 원리

1. **포그라운드 서비스**가 측정 간격(기본 10초)마다 스냅샷을 찍습니다.
   화면 켜짐/꺼짐·충전기 연결 시에는 즉시 찍어 구간 경계를 맞춥니다.
2. 두 스냅샷 사이 구간의 **실제 소모량(mAh)** 은 배터리 전류 센서
   (`BATTERY_PROPERTY_CURRENT_NOW`) × 시간으로 계산합니다.
   기기가 잠들어 있던 긴 구간은 전하량 카운터(`CHARGE_COUNTER`) 또는 잔량 % 변화로 계산합니다.
3. 같은 구간의 CPU 부하, GPU 사용률, 화면 밝기, 네트워크 종류·통신량으로 **전력 모델**
   (`model/PowerModel.kt`)을 계산해 실측 소모량을 구성 요소별로 나눕니다.
   실측이 모델보다 크면 남는 부분은 "시스템/기타", 작으면 비율대로 축소합니다.
4. 구간은 **사용 정보 접근** 권한으로 알아낸 그 시점의 포그라운드 앱에 귀속됩니다.

| 항목 | 출처 |
|---|---|
| 앱 | `UsageStatsManager` 이벤트 (사용 정보 접근 권한) |
| CPU | `/proc/stat` (가능 시) → 안 되면 코어별 클럭 `scaling_cur_freq` 기반 추정 |
| GPU | Adreno `kgsl`, Mali `gpu_busy`, MediaTek `ged` 사용률 → 안 되면 GPU 클럭 |
| 화면 | `PowerManager.isInteractive`, `Settings.System.SCREEN_BRIGHTNESS` |
| 네트워크 | `ConnectivityManager`(Wi-Fi/모바일), `TrafficStats` 통신량 |
| 배터리 | `BatteryManager` 전류·전하량·전압·온도 |

### 한계 (안드로이드 정책상)

- 일반 앱은 **앱별** CPU/GPU 사용량을 읽을 수 없어, 기기 전체 값을 화면에 떠 있는 앱에 귀속시킵니다.
  백그라운드 앱의 소모는 그 시간의 포그라운드 앱 또는 "화면 꺼짐"에 포함됩니다.
- 구성 요소별 비율은 전력 모델 **추정치**입니다 (총량은 센서 실측).
- GPU·CPU 클럭 파일은 기기/보안 정책에 따라 막혀 있을 수 있으며, 앱의 "측정 방식"에 표시됩니다.
- 전류 센서의 단위·부호가 제조사마다 달라 자동 보정합니다. 센서가 없으면 모델 추정치를 씁니다.

## 사용 방법

1. 앱 설치 후 **실시간** 탭 → "사용 정보 접근 허용하기" → 목록에서 *배터리 체크* 허용
2. 알림 허용, (권장) 배터리 최적화에서 제외
3. **측정 시작** — 이후 백그라운드에서 계속 기록 (재부팅 후 자동 재시작)
4. **리포트** 탭에서 날짜·시간을 골라 앱별 소모 확인, 앱을 누르면 상세 원인

## 빌드

요구: JDK 17+, Android SDK (compileSdk 35). 최소 Android 8.0 (API 26).

```bash
./gradlew assembleDebug            # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest        # 계산·기간·DB 로직 단위 테스트
./gradlew testDebugUnitTest -Pscreenshots   # 가짜 데이터로 화면 캡처 (app/screenshots/)
```

## 코드 구조

```
app/src/main/java/com/batterycheck/app/
├── model/      Snapshot·Sample 타입, PowerModel(전력 모델), EnergyAttributor(구간 소모 계산·배분)
├── analysis/   Analyzer(시간대·앱·조건·세션 집계), Insights(원인 분석 문장)
├── collect/    CPU·GPU·배터리·화면·네트워크·포그라운드 앱 측정
├── data/       SQLite 저장소, 설정
├── service/    MonitorService(포그라운드 측정 서비스), BootReceiver
└── ui/         Compose 화면 (실시간·리포트·앱 상세·설정)
```
