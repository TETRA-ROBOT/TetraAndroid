# Tetra Android 

## 설명
- 모바일 오디오에 대한 권한을 사용자로부터 요청
- IP 대역의 로봇 IP 를 찾거나 직접 입력하여 웹 데이터를 가져옴 
- 웹뷰를 통해 로봇의 상태와 명령을 그대로 전달
- 입력한 주소가 싱글관제(`GET /info`)가 아니면 멀티관제(TetraFleetManagement, `GET /api/health`)인지 확인해 같은 웹뷰로 열기
- 웹 관제의 파일 내려받기(멀티관제 CSV·백업 등 `blob:` 링크 포함)를 휴대폰 다운로드 폴더에 저장
- 웹 관제가 연 새 창(멀티관제의 로봇 화면 열기 등)을 앱 안의 팝업 화면으로 표시
- USB 케이블이나 블루투스로 로봇 웹 관제 열기 (와이파이·테더링·USB 디버깅 없이)
  - 로봇에 케이블을 꽂으면 앱이 뜬다 (안드로이드 액세서리 모드). 케이블이 없으면 첫 화면의 "USB·블루투스" 에서 등록한 로봇에 클래식 블루투스(RFCOMM)로 붙는다. 우선순위는 USB > 블루투스 > 와이파이
  - 웹뷰는 앱 안의 중계 서버 `http://127.0.0.1:18080` 을 열고, 중계 서버가 TCP 연결마다 스트림 하나를 만들어 줄 하나에 싣는다 (프레임 규격 판 1)
  - 끊기면 3 초 안에 화면을 덮고 열린 소켓을 모두 닫는다. 이어지면 새로고침 없이 이어 쓰고, 다른 로봇이면 (`GET /info` 로 확인) 처음부터 다시 연다
- 멀티관제·싱글관제 웹의 알림을 휴대폰 알림으로 받기 (설정 → 웹 관제 알림 받기)
  - 앱이 관제 서버와 Socket.IO 연결을 계속 잡고 있다가 알림을 띄운다. 서버를 고칠 필요가 없고 인터넷(FCM)도 필요 없다. 휴대폰은 같은 네트워크(와이파이·VPN)에 있어야 한다
  - 멀티관제: 아이디·비밀번호로 로그인(`POST /api/auth/login`) 후 소켓 `fleet:alert`. 다시 붙으면 놓친 활성 알림(`GET /api/fleet/alerts`)도 띄운다. 해제·확인된 알림은 휴대폰에서도 지운다
  - 싱글관제: 로그인 없이 소켓 `robot:errors`(새로 걸린 오류만) · `robot:event`
  - 비밀번호는 안드로이드 키 저장소 키로 암호화해 둔다
- USB-RS232 변환기로 구동보드·전원보드에 직접 붙어 명령 시험 (설정 → USB 보드 시험)
  - 프로토콜은 tetra_integration 의 `tetra_wheel_driver` / `tetra_power_driver` 와 같다 (115200 8N1, STX 명령 ETX LRC)
  - 빠른 명령(VR·AA·AC1·PQ 등)과 응답 해석, 주기 읽기, 누르고 있는 동안만 움직이는 구동 시험(BV), hex·글자 직접 입력
  - 왕복 반복 시험 (시험소용): 전진 거리 → 쉬기 → 같은 거리 후진 → 쉬기를 정한 횟수만큼(0 = 무한) 되풀이. 예: 1 m · 60 초 · 0
    - 거리는 BV 응답의 오도메트리로 재고 끝에서 속도를 줄인다. 속도는 구동 시험의 바퀴 속도를 쓴다
    - 비상정지·서보 스위치 꺼짐·진행 방향 범퍼·BV 응답 끊김·구간 시간 초과면 멈추고 BV 0 → DB00 을 보낸다
    - 다른 앱으로 가거나 화면을 끄면 멈춘다 (화면은 켜진 채로 둔다)

- GitHub 릴리즈로 자동 업데이트 (설정 → 자동 업데이트 (GitHub 릴리즈), 기본은 꺼짐)
  - 켜 두면 앱을 열 때마다 `https://github.com/TETRA-ROBOT/TetraAndroid/releases/latest` 가 가리키는 태그를 보고, 지금 판보다 versionCode 가 크면 `tetra-<버전>.apk` 를 내려받아 설치한다. "지금 업데이트 확인" 으로 바로 확인할 수도 있다
  - GitHub API 대신 `releases/latest` 의 이동 주소로 태그를 알아낸다 (API 는 로그인 없이 IP 하나당 한 시간 60 번이라 같은 공유기 뒤의 여러 휴대폰이 막힐 수 있다). 그래서 릴리즈의 APK 이름은 꼭 `tetra-<버전>.apk` 여야 한다 (release.yml 이 붙인다)
  - 받은 APK 의 패키지 이름·versionCode 를 확인하고, 서명은 설치할 때 안드로이드가 확인한다. 개발용 키로 서명한 앱 위에는 설치되지 않는다
  - 처음 한 번은 "알 수 없는 앱 설치" 허용과 설치 확인을 묻는다. 이 앱이 스스로 설치한 뒤로는 (Android 12 이상) 묻지 않고 바뀐다. 설치되면 앱이 닫히니 다시 연다
  - 조이스틱 화면처럼 다른 화면에 있으면 첫 화면으로 돌아올 때까지 설치를 미룬다

## 파일 구조
- LogUtil.java : 로그관련 메소드 모음
- MainActivity.kt : 주요 기능들을 명시한 실행점
- NetworkUtil.java : 네트워크 연결부분이 모바일 데이터인지 wifi 인지 체크
- PreferenceHelper.kt : 서버 IP를 로컬에 저장하기 위한 메소드 정의
- TetraAPI.kt : 테트라 ROS 가 잘 구동하는지 확인
- TetraChromeClient.kt : WebChromeClient 구현체(웹페이지에서 일어나는 액션들에 관한 콜백함수)
- TetraWebViewClient.kt : WebViewClient 구현체(웹페이지를 로딩할때 생기는 콜백함수)
- WebDownloadHelper.kt : 웹 관제에서 내려받은 파일을 다운로드 폴더에 저장 (`TetraAndroid` 자바스크립트 객체)
- DownloadFile.kt : 다운로드 폴더에 이어 쓰는 파일 하나
- link/ : USB·블루투스로 웹 관제 열기
  - TunnelProtocol.kt · FrameParser.kt · TunnelSession.kt · LocalRelay.kt · RobotIdentity.kt : 프레임, 스트림·흐름 제어·끊김 판정, 중계 서버, 로봇 확인. 안드로이드 API 를 쓰지 않는다 (단위 시험 link/ 의 FrameParserTest · TunnelSessionTest · LocalRelayTest)
  - Transport.kt : USB·블루투스가 다른 부분 (바이트를 읽고 쓰는 줄)
  - LinkController.kt : 줄 고르기와 다시 잇기, 연결 상태
  - LinkService.kt : 붙어 있는 동안 도는 포그라운드 서비스
  - LinkScreen.kt : 상태 줄, 끊김 덮개, 웹 화면 열기
  - RobotRegisterActivity.kt · LinkRobotStore.kt : 블루투스 로봇 등록·선택
- JoystickActivity.kt : 웹 관제가 동작하지 않을 때 쓰는 비상용 조이스틱 조작 화면
- JoystickView.kt : 원형 가상 조이스틱 뷰
- RosBridgeClient.kt : 로봇 ROSBridge(ws://IP:9090)에 직접 연결해 `/cmd_vel`(geometry_msgs/msg/Twist) 발행
- alert/ : 웹 관제 알림 받기
  - AlertMonitorService.kt : 알림 받기를 켜면 도는 포그라운드 서비스 (부팅·앱 업데이트 뒤 AlertBootReceiver 가 다시 시작)
  - AlertConnection.kt : 서버 하나의 로그인·소켓·재연결
  - SocketIoClient.kt : 받기 전용 작은 Socket.IO 4 클라이언트 (OkHttp 웹소켓)
  - AlertModel.kt : 서버 페이로드 → 휴대폰 알림 (문구는 두 웹과 같게)
  - AlertNotifier.kt · AlertSettings.kt · AlertSettingsActivity.kt : 알림 채널, 설정 저장, 설정 화면
- update/ : GitHub 릴리즈로 자동 업데이트
  - ReleaseInfo.kt : 최신 릴리즈 태그 → versionCode·APK 주소 (단위 시험 ReleaseInfoTest)
  - AppUpdater.kt : 최신 판 확인, APK 내려받기·확인, PackageInstaller 로 설치
  - UpdateInstallReceiver.kt : 설치 결과 (확인 창 띄우기, 실패 알림)
- board/ : USB 보드 시험
  - BoardProtocol.kt : 틀 만들기·응답 찾기·값 해석 (단위 시험 BoardProtocolTest)
  - BoardLink.kt : usb-serial-for-android 로 한 번에 한 명령 주고받기
  - ShuttlePlan.kt : 왕복 반복 시험의 거리·감속·안전 판정 계산 (단위 시험 ShuttlePlanTest)
  - BoardTestActivity.kt : 시험 화면

---

## 버전과 릴리즈 방법

앱 버전은 **git 태그에서 자동으로 계산**합니다. `app/build.gradle` 의 `versionCode`·`versionName` 을 손으로 고치지 않습니다.
형식은 TETRA 공통 규격 `YY.MM.N` (년·월·그 달 안의 순번, 예: `26.11.1`, 1월은 `27.01.1`)이고 태그는 앞에 `v` 를 붙입니다 (`v26.11.1`).

| 빌드한 커밋 | versionName | versionCode |
|---|---|---|
| 태그 `v26.11.1` 바로 위, 고친 파일 없음 | `26.11.1` | `261101` (YY×10000 + MM×100 + N) |
| 태그 뒤 커밋 3개 | `26.11.1-dev+3-abc1234` | `261101` (마지막 태그 값, 덮어 설치 가능) |
| 고친 파일이 있음 | `…-dirty` 가 붙음 | 마지막 태그 값 |
| 새 형식 태그가 없음 | `dev-abc1234` | `16` (예전 1.1.7 과 같은 값) |

- 예전 형식 태그(`v1.1.7` 등)는 무시합니다. 형식이 틀린 새 태그(`v26.13.1`, `v26.11.01`, `v26.11.100`)가 가장 가까우면 빌드가 멈춥니다.
- 순번은 한 달에 99 까지입니다 (versionCode 자리가 두 자리).
- 앱의 설정 창 맨 아래에 "앱 버전 26.11.1" 로 보입니다.

### 릴리즈

1. 배포할 커밋을 `main` 에 올립니다 (`git push origin main`).
2. 그 커밋에 태그를 붙여 올립니다. 이 태그가 올라가면 GitHub Actions(`.github/workflows/release.yml`)가 서명한 APK 를 빌드해 GitHub Releases 에 "TETRA 앱 26.11.1" 로 올립니다.
   ```bash
   git tag v26.11.1
   git push origin v26.11.1
   ```
   - 태그 형식이 `vYY.MM.N` 이 아니면 워크플로가 빌드 전에 멈춥니다.
   - 버전 문자열을 바꾸려고 커밋할 필요는 없습니다.
3. **Releases** 탭에서 `tetra-<버전>.apk`(예: `tetra-26.11.1.apk`) 가 올라갔는지 확인합니다.
4. 로그인하지 않은 상태로 APK 를 받아 보고 SHA-256 을 적어 둡니다 (`sha256sum tetra-26.12.1.apk`). 이 저장소는 공개라 Releases 의 APK 를 누구나 받을 수 있습니다.
   - 주소: `https://github.com/TETRA-ROBOT/TetraAndroid/releases/download/v<버전>/tetra-<버전>.apk`
   - 앱의 GitHub 버튼은 `https://github.com/TETRA-ROBOT/TetraAndroid/releases/latest` 를 열어 늘 최신 릴리즈 APK 를 받게 합니다.
5. 공개 최신 버전 목록(`TETRA-ROBOT/.github` 저장소의 `releases/latest.json`)의 `android` 항목만 새 버전으로 고칩니다.
   - `version`·`tag`(`v<버전>`)·`released_at`·`min_robot_api_level`·`notes`(ko·en)
   - `apk_url` 에는 4번의 주소를 적습니다.
   - 이 목록은 공개 저장소라 배포 노트에 고객명·내부 주소·비밀값을 쓰지 않습니다 (그 저장소의 `releases/README.md`).
   - 고친 뒤 JSON 이 깨지지 않았는지 확인합니다: `python3 -m json.tool releases/latest.json`

---

## 라이선스

[Apache License 2.0](LICENSE) 을 따릅니다. Copyright 2023-2026 TETRA-ROBOT.
