# Tetra Android 

## 설명
- 모바일 오디오에 대한 권한을 사용자로부터 요청
- IP 대역의 로봇 IP 를 찾거나 직접 입력하여 웹 데이터를 가져옴 
- 웹뷰를 통해 로봇의 상태와 명령을 그대로 전달
- 입력한 주소가 싱글관제(`GET /info`)가 아니면 멀티관제(TetraFleetManagement, `GET /api/health`)인지 확인해 같은 웹뷰로 열기
- 웹 관제의 파일 내려받기(멀티관제 CSV·백업 등 `blob:` 링크 포함)를 휴대폰 다운로드 폴더에 저장
- 웹 관제가 연 새 창(멀티관제의 로봇 화면 열기 등)을 앱 안의 팝업 화면으로 표시

## 파일 구조
- LogUtil.java : 로그관련 메소드 모음
- MainActivity.kt : 주요 기능들을 명시한 실행점
- NetworkUtil.java : 네트워크 연결부분이 모바일 데이터인지 wifi 인지 체크
- PreferenceHelper.kt : 서버 IP를 로컬에 저장하기 위한 메소드 정의
- TetraAPI.kt : 테트라 ROS 가 잘 구동하는지 확인
- TetraChromeClient.kt : WebChromeClient 구현체(웹페이지에서 일어나는 액션들에 관한 콜백함수)
- TetraWebViewClient.kt : WebViewClient 구현체(웹페이지를 로딩할때 생기는 콜백함수)
- WebDownloadHelper.kt : 웹 관제에서 내려받은 파일을 다운로드 폴더에 저장
- JoystickActivity.kt : 웹 관제가 동작하지 않을 때 쓰는 비상용 조이스틱 조작 화면
- JoystickView.kt : 원형 가상 조이스틱 뷰
- RosBridgeClient.kt : 로봇 ROSBridge(ws://IP:9090)에 직접 연결해 `/cmd_vel`(geometry_msgs/msg/Twist) 발행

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
4. 공개 최신 버전 목록(`TETRA-ROBOT/.github` 저장소의 `releases/latest.json`)의 `android` 항목을 새 버전으로 고칩니다.
   이 목록은 공개 저장소라 배포 노트에 고객명·내부 주소·비밀값을 쓰지 않습니다 (그 저장소의 `releases/README.md`).
