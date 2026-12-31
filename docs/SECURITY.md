# 보안 점검 운영 가이드

이 저장소가 주기적으로 돌리는 보안 점검과, 사람이 직접 한 번씩 확인해야 하는 설정을 정리한 문서입니다.

## 1. 자동으로 도는 것

| 무엇 | 언제 | 실패하거나 알림이 오면 |
| --- | --- | --- |
| Dependabot (`.github/dependabot.yml`) | 매주 gradle, github-actions, docker 업데이트 PR 생성 (minor/patch는 묶음) | PR의 CI가 통과하면 머지. 실패하면 changelog를 보고 코드 수정 또는 닫기 |
| `security.yml` / `codeql` | 매주 월요일 00:30 UTC, 수동 실행, main 대상 PR | Security 탭 > Code scanning에서 내용 확인 후 수정. 오탐이면 사유를 적고 dismiss |
| `security.yml` / `dependency-submission` | 매주, 수동 실행 (PR에서는 안 돎) | Gradle 의존성 목록을 GitHub에 올려 Dependabot 알림이 간접 의존성까지 보게 합니다. 실패하면 Actions 로그에서 Gradle 오류 확인 |
| `security.yml` / `secret-scan` | 매주, 수동 실행, main 대상 PR | gitleaks가 전체 이력에서 비밀값을 찾으면 실패합니다. 아래 6번 절차로 키를 먼저 폐기한 뒤 처리. 오탐이면 `.gitleaksignore`에 지문(Fingerprint)을 추가 |

모든 action은 커밋 SHA로 고정되어 있습니다. 버전 올리기는 Dependabot PR로 합니다.

## 2. 서버 점검 스크립트

읽기만 하는 스크립트입니다. `PASS`/`WARN`/`INFO`를 출력하고 WARN이 있으면 종료 코드 1입니다. 비밀값은 출력하지 않습니다.

수동 실행:

```bash
cd /home/ubuntu/ai_project/apps/dmib/repo
./scripts/server-security-check.sh          # 화면 출력
./scripts/server-security-check.sh --slack # WARN이 있으면 Slack으로 요약 전송
```

결과는 `${DMIB_HOME}/logs/security-check-YYYYMMDD.log`에도 남습니다 (`DMIB_HOME` 기본값 `/home/ubuntu/ai_project/apps/dmib`).

`sudo -n`이 되는 계정이면 sshd 유효 설정과 방화벽 상태를 더 정확히 봅니다. 안 되면 설정 파일을 직접 읽는 방식으로 대신하고 그렇다고 알려줍니다.

주 1회 cron (월요일 07:30 KST, 봇이 도는 08:00~11:00 KST를 피함). 서버 시간대가 UTC이면 `30 22 * * 0`(일요일 22:30 UTC)으로 바꿉니다.

```cron
30 7 * * 1 /home/ubuntu/ai_project/apps/dmib/repo/scripts/server-security-check.sh --slack >/dev/null 2>&1
```

`crontab -e`로 넣습니다. 로그 파일은 계속 쌓이므로 가끔 오래된 것을 지웁니다.

## 3. GitHub 저장소 설정 체크리스트 (소유자가 직접 켜기)

Settings 에서 다음을 확인합니다.

- [ ] Code security: Secret scanning 켜기, Push protection 켜기
- [ ] Code security: Dependabot alerts, Dependabot security updates 켜기
- [ ] Code security: Private vulnerability reporting 켜기
- [ ] Branches: main 보호 규칙. PR 필수, 필수 상태 점검(CI, `security` 워크플로 작업들) 지정, force push 금지, 브랜치 삭제 금지
- [ ] 계정: 2단계 인증(2FA) 켜기. 복구 코드는 따로 보관

## 4. OCI 콘솔 체크리스트

- [ ] Security List 또는 NSG의 인바운드 규칙은 22/tcp 하나만, 소스는 소유자 IP 대역으로 제한
- [ ] 8080, 15432 인바운드 규칙이 없음 (앱과 DB는 서버 안에서만 접근)
- [ ] 인스턴스 OS 업데이트와 재부팅이 밀려 있지 않음 (서버 스크립트의 WARN과 함께 확인)

서버 방화벽은 안쪽 방어선일 뿐이고, 바깥쪽 방어선은 OCI 콘솔 설정입니다. 스크립트는 콘솔 설정을 볼 수 없습니다.

## 5. 이 문서의 한계

- 스크립트의 포트/Docker 점검은 서버에 `ss`, `docker` 가 있어야 합니다. 없으면 INFO로 건너뜁니다.
- docker 점검은 실행 중인 컨테이너만 봅니다.

## 6. 비밀값 유출 시 절차

공통 순서는 폐기, 교체, 재배포입니다. 새 키를 먼저 만들 필요 없이, 유출된 키는 일단 바로 폐기합니다.

1. 유출된 키를 발급처에서 폐기하거나 재발급
   - Slack webhook: Slack 앱 설정의 Incoming Webhooks에서 해당 URL을 삭제하고 새로 발급
   - Gemini API 키: Google AI Studio(또는 Cloud 콘솔)에서 키 삭제 후 새로 발급
   - OpenAI API 키: OpenAI 대시보드의 API keys에서 Revoke 후 새로 발급
2. 서버의 `runtime/.env`에서 해당 값만 새 값으로 교체 (권한 600 유지)
3. 봇 재배포 (`runtime/dmib.sh`로 컨테이너 재시작)하고 로그에서 정상 동작 확인
4. 키가 git 이력이나 로그에 들어갔다면 이력 정리보다 폐기가 우선입니다. 폐기만 해도 그 키는 쓸 수 없습니다
5. 사용 내역(발급처 사용량 화면)에서 폐기 전에 낯선 호출이 있었는지 확인
