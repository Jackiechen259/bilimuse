#!/usr/bin/env bash
# 在 android/ 目录下运行 Gradle；仅对依赖仓库的网络/限流错误重试，不掩盖测试或编译失败。
set -euo pipefail

max_attempts="${GRADLE_RETRY_ATTEMPTS:-4}"
log_file="$(mktemp)"
trap 'rm -f "${log_file}"' EXIT

common_args=(
  --no-daemon
  --console=plain
  -Dorg.gradle.internal.repository.max.retries=6
  -Dorg.gradle.internal.repository.initial.backoff=1000
)

for (( attempt = 1; attempt <= max_attempts; attempt++ )); do
  echo "::group::Gradle (${attempt}/${max_attempts}): ./gradlew ${common_args[*]} $*"
  : > "${log_file}"
  set +e
  ./gradlew "${common_args[@]}" "$@" 2>&1 | tee "${log_file}"
  status=${PIPESTATUS[0]}
  set -e
  echo "::endgroup::"

  if [[ ${status} -eq 0 ]]; then
    exit 0
  fi
  if [[ ${attempt} -eq ${max_attempts} ]]; then
    exit "${status}"
  fi

  if grep -qE 'Received status code 429|Too Many Requests|Could not (resolve|GET|get resource)|Read timed out|Connection reset|Connect timed out|UnknownHostException|Temporary failure in name resolution' "${log_file}"; then
    delay=$(( attempt * 15 ))
    echo "::warning::Gradle 依赖下载遇到网络/限流错误，${delay}s 后重试（下一次 ${attempt}/${max_attempts}）"
    sleep "${delay}"
  else
    exit "${status}"
  fi
done
