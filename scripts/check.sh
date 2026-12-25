#!/usr/bin/env bash
# Every local check, in the Nix dev shell; stops at the first failure. kirizuku-api (api/) has its own.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."

if [[ -z "${KIRIZUKU_CHECK_IN_DEV_SHELL:-}" ]]; then
  KIRIZUKU_CHECK_IN_DEV_SHELL=1 exec nix develop --command "${BASH_SOURCE[0]}" "$@"
fi

current="setup"

finish() {
  local -r status=$?
  if ((status == 0)); then
    printf '\nAll checks passed.\n'
  else
    printf '\nFAILED (exit %d): %s\n' "$status" "$current" >&2
  fi
}
trap finish EXIT

step() {
  current=$1
  printf '\n==> %s\n' "$current"
}

rust=manager/src/main/rust
targets=(aarch64-linux-android armv7-linux-androideabi i686-linux-android x86_64-linux-android)

step "Formatting (ktfmt, rustfmt, shellharden, shfmt, nixfmt)"
cargo fmt --manifest-path "$rust/Cargo.toml" --all --check
git ls-files -co --exclude-standard -z '*.kt' '*.kts' ':!api/**' \
  | xargs -0 ktfmt --kotlinlang-style --enable-editorconfig --dry-run --set-exit-if-changed --quiet
git ls-files -co --exclude-standard -z '*.sh' ':!api/**' | xargs -0 shellharden --check
git ls-files -co --exclude-standard -z '*.sh' ':!api/**' | xargs -0 shfmt -d
nixfmt --check flake.nix

step "Shell (shellcheck)"
git ls-files -co --exclude-standard -z '*.sh' ':!api/**' | xargs -0 shellcheck --enable=all

step "Lua (stylua, selene, lua-language-server)"
stylua --check docs/lua-api extensions/src/main/assets/extensions manager/src/main/assets/extensions
selene extensions/src/main/assets/extensions manager/src/main/assets/extensions
lua-language-server --check . --checklevel=Warning

step "Rust (clippy for every ABI and the host tests, host tests, cargo deny, cargo machete)"
# From the workspace, so its .cargo/config.toml applies; host-clippy and host-test are its aliases.
(
  cd "$rust"
  for target in "${targets[@]}"; do
    cargo clippy --target "$target" --target-dir target/clippy -- -D warnings
  done
  cargo host-clippy -- -D warnings
  cargo host-test
  cargo deny check
  cargo machete
)

step "Kotlin and Android (detekt, lint, unit tests)"
gradle check

# A reference into a slice from outside the Toolbox fails this build or its lint (MissingClass). One slice off alone is
# not built: a reference between two slices goes unnoticed until someone builds that combination.
step "Toolbox off (release build and lint)"
gradle :manager:packageRelease :manager:lintRelease -Pkiri.toolbox=false

step "Native dependencies (one ABI's native build; nothing beyond Android's libc, libm, libdl and liblog)"
gradle :manager:externalNativeBuildDebug
host=$(uname -s)
readelf="${ANDROID_NDK_ROOT:?the dev shell sets it}/toolchains/llvm/prebuilt/${host,,}-x86_64/bin/llvm-readelf"
found=$(find manager/build/intermediates/cxx/Debug -path '*/obj/*' -name '*.so')
mapfile -t natives <<<"$found"
[[ -n "$found" ]]
for native in "${natives[@]}"; do
  needed=$("$readelf" --dynamic "$native" | sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p')
  unexpected=$(grep -vxE 'lib(c|m|dl|log)\.so' <<<"$needed" || true)
  if [[ -n "$unexpected" ]]; then
    printf '%s depends on %s\n' "$native" "$unexpected" >&2
    exit 1
  fi
done
