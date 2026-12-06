# 위스펠 GitHub 릴리스 배포

갤럭시의 **업데이트 확인**과 Windows의 `Update-Wispel.ps1 -CheckOnly`는 [최신 정식 릴리스](https://github.com/poyal/wispel/releases/latest)를 조회합니다. 최초 설치에는 릴리스에 첨부된 APK를 사용합니다. 등록한 갤럭시에서는 **기기 설정 → 업데이트 → 업데이트 확인**을 열고 새 버전이 보이면 APK 다운로드와 시스템 설치 승인을 진행합니다.

최근 실기기 결과와 자산 해시는 [1.2.1 배포 기록](releases/v1.2.1/README.md)에 있습니다.

## 배포 파일 준비

1. Android의 `versionName`과 Windows 프로젝트의 `Version`을 릴리스 버전으로 맞춥니다. Android의 `versionCode`는 직전 배포보다 높입니다. APK의 앱 ID는 `app.wispel.phone`이며 첫 배포 때 사용한 서명 키를 계속 사용합니다. 공개 인증서 지문은 [release-certificate.sha256](../android-phone/release-certificate.sha256)에 있습니다.
2. 실기기 검증에 사용한 서명 APK를 고정하고 SHA-256과 바이트 수를 기록합니다. 같은 소스로 Windows x64 자체 포함 빌드를 새 폴더에 게시합니다. 서버의 배포 폴더와 운영 데이터 폴더는 분리합니다.
3. [Pack-Release.ps1](../scripts/Pack-Release.ps1)에 버전, APK, 서버 게시 폴더, 새 출력 경로, Android Build Tools 경로를 전달합니다. 이 명령은 APK 서명·패키지·버전과 서버 DLL 버전을 확인하고 체크섬을 생성합니다.

```powershell
$version = '1.2.1'
dotnet publish windows-server/Wispel.csproj -c Release -r win-x64 --self-contained true -o "artifacts/server-$version"
.\scripts\Pack-Release.ps1 -Version $version -Apk "artifacts/candidate/wispel-$version.apk" -ServerPublish "artifacts/server-$version" -OutputDirectory "artifacts/dist-$version" -AndroidBuildTools "$env:ANDROID_HOME/build-tools/35.0.0"
```

| 첨부 파일 | 앱에서 검사하는 값 |
| --- | --- |
| `wispel-1.2.1.apk` | 공식 다운로드 URL, GitHub 자산의 바이트 수와 SHA-256, APK 서명 |
| `wispel-1.2.1-windows-x64.zip` | Windows 업데이터가 공식 URL과 SHA-256을 확인하고 압축 안의 버전을 검사 |
| `wispel-1.2.1.sha256` | APK와 Windows ZIP의 SHA-256을 각각 한 줄씩 기록. 각 줄은 64자리 16진수, 공백 두 칸, 파일명 순서 |

APK 해시 한 줄만 적으면 기존 갤럭시 앱은 새 버전 조회 단계에서 파일 목록 오류를 표시합니다. 버전마다 세 파일을 한 세트로 준비합니다.

## 초안에서 정식 게시까지

1. 배포할 Android·Windows 소스와 문서를 커밋하고 원격 커밋을 확인합니다. 기존 태그와 릴리스를 확인한 뒤 해당 소스에 `v1.2.1` 형식의 태그를 붙입니다. 서명 키, 운영 설정, DB, 기기 로그는 배포 대상에서 제외합니다.
2. GitHub CLI에서 `gh release create v1.2.1 --repo poyal/wispel --verify-tag --draft --title "위스펠 1.2.1" --notes-file <릴리스노트>`로 초안을 만들고 세 파일을 올립니다. 초안이 이미 있으면 태그와 기존 첨부 파일을 비교하고 빠진 파일만 추가합니다. 같은 이름의 바이트가 다르면 충돌을 먼저 확인합니다.
3. 자산 세 개가 모두 `uploaded`인지 확인합니다. GitHub API의 각 `size`와 `digest`를 로컬 원본과 대조합니다. 초안 자산을 새 폴더에 다시 내려받아 계산한 SHA-256도 모두 일치해야 합니다.
4. `gh release edit v1.2.1 --repo poyal/wispel --draft=false --latest`로 게시합니다. 비로그인 상태로 [앱이 읽는 API](https://api.github.com/repos/poyal/wispel/releases/latest)를 열어 태그, `draft=false`, `prerelease=false`를 확인합니다. 공개 다운로드 URL에서 세 파일을 다시 받아 크기와 SHA-256을 원본과 비교합니다. 게시 후 파일을 수정해야 하면 다음 버전과 새 태그로 배포합니다.

## 갤럭시 판정과 기록

- 이전 버전에서 **업데이트 확인**을 눌렀을 때 설치 버전, 최신 확인 버전, 해당 버전의 **APK 다운로드** 버튼을 함께 확인합니다. 이미 같은 버전인 정식 앱에서는 **최신 버전을 사용하고 있어요.**가 정상입니다.
- 등록된 시험폰이 이미 최신이면 설치본을 삭제하거나 데이터를 지우지 않습니다. 같은 업데이트 코드와 공개 피드를 쓰는 하위 버전 시험 앱을 별도 앱 ID로 설치해 조회할 수 있습니다. 이 경우 기록에 시험판의 앱 ID와 버전을 명시하고 설치·데이터 이전 결과는 별도 시험에서 확인합니다.
- 설치까지 시험할 때는 같은 앱 ID와 서명의 이전 정식 APK가 등록된 시험폰을 사용합니다. 별도 ID의 시험 앱은 공개 APK와 패키지명이 달라 설치 검증을 통과할 수 없습니다. 전용 시험폰을 초기화해야 한다면 기존 등록·암호화 키가 지워지는 점을 먼저 확인하고, 재등록을 끝낸 시점을 비교 기준으로 기록합니다.
- 업데이트 후 무인 수신을 확인하려면 Android 설치 완료 뒤 **열기**를 누르지 않습니다. Android UID·최초 설치 시각과 서버 등록 ID를 비교하고, 패키지 교체 직후 수신 서비스가 복귀했는지 확인합니다. 두 기기를 잠근 뒤 시험 단축어를 한 번 실행하고 서버 신규 접수·확인 응답과 해당 태그의 Android 시스템 알림 게시 횟수를 각각 셉니다.
- 버전별 기록에는 소스 태그, 모델·설치 버전, 표시된 문구, 자산 해시와 바이트 수, 확인한 범위를 남깁니다. 실기기 화면의 등록 정보와 메시지 본문은 공개 기록에서 제외합니다.

페리로그의 검증된 APK 고정·초안 재다운로드 절차와 여백의 공개 파일 대조·버전별 시험 기록을 참고했습니다. [페리로그 배포 문서](https://github.com/poyal/perilog/blob/main/docs/release.md) · [여백 배포 문서](https://github.com/poyal/yeobaek/blob/main/docs/release.md)
