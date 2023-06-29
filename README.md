# Tetra Android 

## 설명
- 모바일 오디오에 대한 권한을 사용자로부터 요청
- IP 대역의 로봇 IP 를 찾거나 직접 입력하여 웹 데이터를 가져옴 
- 웹뷰를 통해 로봇의 상태와 명령을 그대로 전달

## 파일 구조
- LogUtil.java : 로그관련 메소드 모음
- MainActivity.kt : 주요 기능들을 명시한 실행점
- NetworkUtil.java : 네트워크 연결부분이 모바일 데이터인지 wifi 인지 체크
- PreferenceHelper.kt : 서버 IP를 로컬에 저장하기 위한 메소드 정의
- TetraAPI.kt : 테트라 ROS 가 잘 구동하는지 확인
- TetraChromeClient.kt : WebChromeClient 구현체(웹페이지에서 일어나는 액션들에 관한 콜백함수)
- TetraWebViewClient.kt : WebViewClient 구현체(웹페이지를 로딩할때 생기는 콜백함수)
- WebInterfaceListener.kt : 웹뷰와 앱간의 통신 하기 위한 메소드 정의
