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

## 릴리즈 방법

이 프로젝트는 GitHub Actions를 통해 자동으로 릴리즈 APK 파일을 생성하고 GitHub 릴리즈에 업로드합니다.

릴리즈를 생성하려면 다음 단계를 따르세요.

1.  **버전 정보 수정**
    *   `app/build.gradle` 파일의 `defaultConfig` 블록에서 `versionCode`와 `versionName`을 새로운 버전으로 올립니다.

    ```gradle
    defaultConfig {
        // ...
        versionCode 2
        versionName "1.0.1"
        // ...
    }
    ```

2.  **변경사항 커밋**
    *   수정된 `app/build.gradle` 파일과 다른 코드 변경사항을 커밋합니다.
    ```bash
    git add app/build.gradle
    git commit -m "Bump version to 1.0.1"
    ```

3.  **Git 태그 생성**
    *   `versionName`과 동일한 이름으로 `v` 접두사를 붙여 Git 태그를 생성합니다.
    ```bash
    git tag v1.0.1
    ```

4.  **태그 푸시**
    *   생성한 태그를 원격 저장소(origin)로 푸시합니다. 이 명령어가 실행되면 GitHub Actions가 자동으로 시작됩니다.
    ```bash
    git push origin v1.0.1
    ```

5.  **릴리즈 확인**
    *   GitHub 저장소의 **Releases** 탭으로 이동하여 워크플로우가 성공적으로 완료되었는지, 새로운 릴리즈와 `app-release.apk` 파일이 업로드되었는지 확인합니다.
