#!/usr/bin/env bash
# 서버 보안 점검 (읽기 전용). 서버에서 직접 실행합니다.
#   사용: scripts/server-security-check.sh [--slack]
# PASS/WARN/INFO 를 출력하고, WARN 이 하나라도 있으면 종료 코드 1 입니다.
# 비밀값은 절대 출력하지 않습니다 (키 이름·권한만).
set -euo pipefail

DMIB_HOME="${DMIB_HOME:-/home/ubuntu/ai_project/apps/dmib}"
ENV_FILE="${DMIB_HOME}/runtime/.env"
LOG_DIR="${DMIB_HOME}/logs"
SEND_SLACK=0
[ "${1:-}" = "--slack" ] && SEND_SLACK=1

REPORT="$(mktemp)"
trap 'rm -f "${REPORT}"' EXIT
WARN_COUNT=0
PASS_COUNT=0

pass() { PASS_COUNT=$((PASS_COUNT + 1)); echo "PASS $*" | tee -a "${REPORT}"; }
info() { echo "INFO $*" | tee -a "${REPORT}"; }
warn() { WARN_COUNT=$((WARN_COUNT + 1)); echo "WARN $*" | tee -a "${REPORT}"; }

# 비밀번호 없이 sudo 가 되면 SUDO 에 담는다.
SUDO=""
if [ "$(id -u)" -eq 0 ]; then
  SUDO=""
elif sudo -n true 2>/dev/null; then
  SUDO="sudo -n"
fi

# ---------- 1. sshd ----------
check_sshd() {
  local cfg=""
  if [ "$(id -u)" -eq 0 ] || [ -n "${SUDO}" ]; then
    cfg="$(${SUDO} sshd -T 2>/dev/null | tr '[:upper:]' '[:lower:]' || true)"
  fi
  if [ -z "${cfg}" ]; then
    # sshd -T 를 못 쓰면 설정 파일을 직접 읽는다 (먼저 나온 값이 우선).
    info "sshd -T 불가(sudo 필요). 설정 파일을 직접 읽습니다 (Match 블록·기본값은 반영 못 함)"
    cfg="$(cat /etc/ssh/sshd_config.d/*.conf /etc/ssh/sshd_config 2>/dev/null \
      | sed 's/#.*//' | tr '[:upper:]' '[:lower:]' | awk 'NF>=2 && !seen[$1]++ {print $1, $2}' || true)"
  fi
  local key want val
  for key in passwordauthentication kbdinteractiveauthentication; do
    val="$(echo "${cfg}" | awk -v k="${key}" '$1==k {print $2; exit}')"
    if [ "${val}" = "no" ]; then pass "sshd ${key}=no"
    elif [ -z "${val}" ]; then warn "sshd ${key} 값을 확인하지 못함 (기본값은 yes 일 수 있음)"
    else warn "sshd ${key}=${val} (no 여야 함)"; fi
  done
  want="no|prohibit-password|without-password"
  val="$(echo "${cfg}" | awk '$1=="permitrootlogin" {print $2; exit}')"
  if [ -n "${val}" ] && grep -Eq "^(${want})$" <<< "${val}"; then pass "sshd permitrootlogin=${val}"
  elif [ -z "${val}" ]; then warn "sshd permitrootlogin 값을 확인하지 못함"
  else warn "sshd permitrootlogin=${val} (no 또는 prohibit-password 여야 함)"; fi
}

# ---------- 2. 열린 포트 ----------
check_ports() {
  if ! command -v ss >/dev/null 2>&1; then info "ss 없음: 포트 점검 건너뜀"; return; fi
  local listen addr port bad=0
  listen="$(ss -tln 2>/dev/null | awk 'NR>1 {print $4}')"
  while read -r addr; do
    [ -z "${addr}" ] && continue
    port="${addr##*:}"
    case "${addr}" in
      127.*|"[::1]"*) continue ;;
    esac
    # 0.0.0.0 / [::] / * 및 외부 IP 바인딩
    if [ "${port}" != "22" ]; then
      warn "외부에서 열린 포트: ${addr}"
      bad=1
    fi
  done <<< "${listen}"
  [ "${bad}" -eq 0 ] && pass "22 외에 외부에 열린 TCP 포트 없음"
  local p
  for p in 8080 15432; do
    if grep -Eq "^(0\.0\.0\.0|\[::\]|\*):${p}$" <<< "${listen}"; then
      warn "포트 ${p} 가 모든 인터페이스에 열려 있음 (127.0.0.1 이어야 함)"
    elif grep -q ":${p}$" <<< "${listen}"; then
      pass "포트 ${p} 는 로컬 전용"
    else
      info "포트 ${p} 리스닝 없음 (서비스 중지 상태일 수 있음)"
    fi
  done
}

# ---------- 3. 방화벽 ----------
check_firewall() {
  local out=""
  if command -v ufw >/dev/null 2>&1; then
    out="$(${SUDO} ufw status 2>/dev/null | head -1 || true)"
    [ -n "${out}" ] && info "ufw: ${out}"
  fi
  if [ -z "${out}" ] && command -v iptables >/dev/null 2>&1 ; then
    out="$(${SUDO} iptables -S INPUT 2>/dev/null | head -1 || true)"
    [ -n "${out}" ] && info "iptables INPUT: ${out}"
  fi
  [ -z "${out}" ] && info "서버 방화벽 상태를 확인하지 못함 (sudo 필요할 수 있음)"
  info "바깥쪽 방화벽은 OCI Security List/NSG 입니다. 콘솔에서 따로 확인하세요 (docs/SECURITY.md)"
}

# ---------- 4. .env 권한 ----------
check_env_file() {
  if [ ! -e "${ENV_FILE}" ]; then warn "${ENV_FILE} 없음"; return; fi
  local mode owner
  mode="$(stat -c '%a' "${ENV_FILE}")"
  owner="$(stat -c '%U' "${ENV_FILE}")"
  if [ "${mode}" = "600" ] || [ "${mode}" = "400" ]; then pass ".env 권한 ${mode}"
  else warn ".env 권한 ${mode} (600 이어야 함)"; fi
  if [ "${owner}" = "$(id -un)" ]; then pass ".env 소유자 ${owner}"
  else warn ".env 소유자 ${owner} (현재 사용자 $(id -un) 와 다름)"; fi
}

# ---------- 5. 자동 보안 업데이트 ----------
check_updates() {
  if dpkg -s unattended-upgrades >/dev/null 2>&1; then
    local auto
    auto="$(grep -hs 'Unattended-Upgrade' /etc/apt/apt.conf.d/20auto-upgrades | grep -o '"[0-9]*"' | tr -d '"' || true)"
    if [ "${auto}" = "1" ]; then pass "unattended-upgrades 설치됨, 켜져 있음"
    else warn "unattended-upgrades 는 설치됐지만 /etc/apt/apt.conf.d/20auto-upgrades 에서 꺼져 있음"; fi
  else
    warn "unattended-upgrades 미설치"
  fi
  local n
  n="$(apt list --upgradable 2>/dev/null | grep -c -- '-security' || true)"
  info "적용 대기 중인 보안 업데이트: ${n}건"
  if [ -e /var/run/reboot-required ]; then warn "재부팅 필요 (/var/run/reboot-required)"
  else pass "재부팅 필요 없음"; fi
}

# ---------- 6. Docker ----------
check_docker() {
  if ! command -v docker >/dev/null 2>&1; then info "docker 없음: 건너뜀"; return; fi
  if ! docker ps >/dev/null 2>&1; then info "docker 접근 불가(권한): 컨테이너 점검 건너뜀"; return; fi
  local name user ports
  while read -r name; do
    [ -z "${name}" ] && continue
    user="$(docker inspect -f '{{.Config.User}}' "${name}" 2>/dev/null || true)"
    if [ -z "${user}" ] || [ "${user}" = "root" ] || [ "${user}" = "0" ]; then
      case "${name}" in
        *postgres*|*db*) info "컨테이너 ${name}: root 로 시작 (postgres 는 스스로 권한을 낮춤)" ;;
        *) warn "컨테이너 ${name}: root 로 실행 중 (Dockerfile 에 USER 지정 필요)" ;;
      esac
    else
      pass "컨테이너 ${name}: 사용자 ${user}"
    fi
    ports="$(docker port "${name}" 2>/dev/null | grep -Ev '(^|-> )127\.0\.0\.1:' || true)"
    if [ -n "${ports}" ]; then warn "컨테이너 ${name}: 127.0.0.1 이 아닌 곳에 게시된 포트 있음"; fi
  done < <(docker ps --format '{{.Names}}')
  info "docker 그룹 구성원: $(getent group docker | cut -d: -f4)"
}

# ---------- 7. fail2ban ----------
check_fail2ban() {
  if command -v fail2ban-client >/dev/null 2>&1 || dpkg -s fail2ban >/dev/null 2>&1; then
    pass "fail2ban 설치됨"
  else
    info "fail2ban 없음 (선택 사항)"
  fi
}

# ---------- 8. 디스크 ----------
check_disk() {
  local use
  use="$(df -P / | awk 'NR==2 {gsub("%","",$5); print $5}')"
  if [ "${use}" -gt 85 ]; then warn "디스크 사용률 ${use}% (85% 초과)"
  else pass "디스크 사용률 ${use}%"; fi
}

# ---------- Slack ----------
json_escape() { sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' | awk '{printf "%s\\n", $0}'; }

send_slack() {
  [ -r "${ENV_FILE}" ] || { echo "INFO Slack 건너뜀: .env 를 읽을 수 없음"; return; }
  local url text
  # 한 키만 뽑는다. .env 전체를 source 하지 않는다.
  # URL 은 curl 인자로 넘기지 않는다(ps 로 다른 사용자에게 보임). -K 로 설정 파일처럼 넘긴다.
  url="$(grep -m1 '^SLACK_WEBHOOK_URL=' "${ENV_FILE}" | cut -d= -f2- | tr -d '"'"'"'\r' || true)"
  [ -n "${url}" ] || { echo "INFO Slack 건너뜀: SLACK_WEBHOOK_URL 없음"; return; }
  text="$(printf '보안 점검 WARN %s건 (%s)\n%s' "${WARN_COUNT}" "$(hostname -s)" "$(grep '^WARN' "${REPORT}")")"
  printf '{"text":"%s"}' "$(printf '%s' "${text}" | json_escape)" \
    | curl -fsS --max-time 15 -H 'Content-Type: application/json' --data-binary @- \
        -K <(printf 'url = "%s"\n' "${url}") >/dev/null \
    && echo "INFO Slack 전송 완료" || echo "INFO Slack 전송 실패"
}

echo "== 서버 보안 점검 $(date '+%Y-%m-%d %H:%M:%S') ==" | tee -a "${REPORT}"
check_sshd; check_ports; check_firewall; check_env_file
check_updates; check_docker; check_fail2ban; check_disk
echo "== 요약: PASS ${PASS_COUNT}, WARN ${WARN_COUNT} ==" | tee -a "${REPORT}"

mkdir -p "${LOG_DIR}" 2>/dev/null && cp "${REPORT}" "${LOG_DIR}/security-check-$(date +%Y%m%d).log" || echo "INFO 로그 파일 저장 실패: ${LOG_DIR}"

if [ "${WARN_COUNT}" -gt 0 ]; then
  [ "${SEND_SLACK}" -eq 1 ] && send_slack
  exit 1
fi
