# Android Agent · M21 기기 진단

[M21](https://github.com/Yushin-L/android-agent/milestone/22)의 첫 단말 시험용 앱이다. 운영 앱과 패키지 이름, 서명, 저장소가 다르다. 기존 Android Agent에 로그인하거나 운영 APK를 지울 필요가 없다. 진단 앱은 공유 서버나 모델에 연결하지 않는다.

## 빌드와 시험

프로젝트 루트에서 기존 [ARM64 빌더](../README.md#빌드)를 사용한다. JDK 17, API 35, D8과 aapt가 필요하다. 의존 파일은 해시를 대조한 뒤 Git에서 제외된 `app/downloads/m21`에 보관한다. 두 번째 명령은 외부 네트워크 없이 빌드하고 JVM 시험, APK 서명 및 구성 검사를 수행한다.

```sh
python3 app/m21/prepare.py
docker run --rm --network none --user "$(id -u):$(id -g)" \
  -v "$PWD/app:/work" --entrypoint bash android-agent-probe-builder:api35 m21/build.sh
```

결과 파일은 `app/artifacts/android-agent-m21-lab.apk`다. `m21-lab.keystore`는 로컬 진단용 서명키이며 운영 서명에 사용하지 않는다. 일반 앱 빌드는 이 디렉터리를 포함하지 않는다.

## 갤럭시에서 확인할 수 있는 범위

1. **가상 화면 검사**는 디버깅이나 페어링 없이 실행할 수 있다. 앱 자체 화면에 표시한 색상을 읽어 렌더링을 확인하고 화면을 해제한다. Chrome은 일반 앱 권한으로 실행 허용 여부만 조회한다. 허용 결과도 실제 실행이나 다른 앱의 관찰·입력을 보장하지 않는다.
2. **페어링**은 선택 사항이다. 신뢰하는 Wi-Fi에서 시스템 설정과 이 앱을 분할 화면으로 연다. 개발자 옵션에서 무선 디버깅을 허용하고 ‘페어링 코드로 기기 페어링’을 선택한다. 팝업의 포트와 6자리 코드를 입력하고 키 등록을 확인한다. 이 키는 ADB 권한을 갖는다. 진단 앱은 Android Keystore에 키를 두고 셸을 열지 않는다.
3. **TLS 연결 확인**에는 무선 디버깅 첫 화면의 연결 포트가 필요하다. 페어링 팝업의 포트와 다르고 바뀔 수 있다. 이 폰의 루프백 주소로만 연결하며 TLS 응답을 확인한 뒤 즉시 닫는다. 진단 앱을 다시 열어 코드 재입력 없이 연결되는지 확인한다. 이 단계에서는 포트를 수동으로 지정하며 자동 복구를 시험할 수 없다.
4. **종료**할 때 앱에서 저장된 키를 삭제하고 시스템의 페어링된 기기에서 AndroidAgent-M21을 지운다. 무선 디버깅도 직접 끈다. 등록 직후 중단되거나 앱이 비정상 종료된 경우에도 양쪽을 확인한다.

연결 시험은 서버 인증서를 별도로 고정하지 않는 [libadb-android](https://github.com/MuntashirAkon/libadb-android/tree/3.1.1)의 페어링과 TLS 구현을 사용한다. 시스템에 표시되는 이 기기의 포트만 입력한다. TLS 응답만으로 상대 프로세스의 신원이나 셸 실행 권한을 증명할 수 없다. 진단 결과를 다른 동작의 승인 근거로 쓰지 않는다.

기기 모델, Android·One UI 버전, 각 단계의 결과만 [#172](https://github.com/Yushin-L/android-agent/issues/172)와 [#174](https://github.com/Yushin-L/android-agent/issues/174)에 남긴다. 페어링 코드·주소·포트·키와 설정 화면은 공유하지 않는다. [#176](https://github.com/Yushin-L/android-agent/issues/176)의 네트워크 전환과 재부팅 시험은 전용 서비스가 연결된 뒤 별도로 진행한다.
