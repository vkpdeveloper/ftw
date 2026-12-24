#!/usr/bin/env bash
# Builds a release of CalmOS and packs it for the computer this runs on: a zip with CalmOS.app on a Mac, a .deb on Linux,
# a zip with the program on Windows (in Git Bash). It lands in <cargo's target folder>/package.
# Usage: scripts/package.sh <version, like 1.2.3>
# Linux needs what `make linux` in apps/desktop/native/pam_calmos needs (libpam0g-dev, libssl-dev), and dpkg-dev.
set -euo pipefail
umask 022
cd "$(dirname "$0")/.."

version=${1:-}
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Usage: $0 <version, like 1.2.3>" >&2; exit 2; }
desktop=../desktop
target=${CARGO_TARGET_DIR:-target}
out=$target/package
work=$out/work
rm -rf "$out"
mkdir -p "$work"

build() {
  CALMOS_VERSION=$version cargo build --release --locked -p calm-app --no-default-features
}

# Everything `resources` in crates/app/src/main.rs looks for, but the system's own helpers.
put_resources() {
  mkdir -p "$1"
  cp -R "$desktop/extension" licenses "$1/"
  cp crates/app/resources/icon.png "$1/"
  put_library_licenses >"$1/licenses/libraries.txt"
}

# The licence of every crate in the program, each text once under the crates it is for. licenses/ has those of the few
# that come without theirs.
put_library_licenses() {
  local crate folder text texts=$work/texts
  mkdir "$texts"
  cargo metadata --format-version 1 --locked --filter-platform "$(rustc --print host-tuple)" |
    jq -r '.packages[] | select(.source) | "\(.name) \(.version) (\(.license // "see below"))\t\(.manifest_path)"' | tr -d '\r' | tr '\\' / |
    while IFS=$'\t' read -r crate folder; do
      folder=${folder%/Cargo.toml}
      # Rune's crates have theirs at the top of its repository.
      [[ -n $(find "$folder" -maxdepth 1 -iname 'licen[sc]e*') || $folder != */git/checkouts/* ]] || folder=$folder/../..
      find "$folder" "$folder/upstream" -maxdepth 1 -type f \( -iname 'licen[sc]e*' -o -iname 'copying*' -o -iname 'notice*' \) 2>/dev/null |
        while read -r text; do
          cp "$text" "$work/text"
          text=$texts/$(cksum <"$work/text" | tr ' ' -)
          mv "$work/text" "$text"
          echo "$crate" >>"$text.of"
        done || true
    done
  for text in "$texts"/*.of; do
    cat "$text" && echo && cat "${text%.of}" && printf '\n\n----------------------------------------\n\n'
  done
}

# Builds a folder of apps/desktop/native in a copy, so nothing is left behind in apps/desktop.
make_native() {
  cp -R "$desktop/native/$1" "$work/"
  rm -rf "$work/$1/build"
  make -C "$work/$1" "$2"
}

package_mac() {
  local contents=$out/CalmOS.app/Contents arch=x64 size
  local resources=$contents/Resources
  [[ $(uname -m) != arm64 ]] || arch=arm64
  MACOSX_DEPLOYMENT_TARGET=$(plutil -extract LSMinimumSystemVersion raw packaging/Info.plist) build
  make_native pam_calmos mac
  make_native calmos_mic mac

  put_resources "$resources"
  # The updater, the Electron app's too, starts Contents/MacOS/CalmOS.
  mkdir -p "$contents/MacOS"
  cp "$target/release/calmos" "$contents/MacOS/CalmOS"
  cp packaging/Info.plist "$contents/Info.plist"
  plutil -replace CFBundleShortVersionString -string "$version" "$contents/Info.plist"
  plutil -replace CFBundleVersion -string "$version" "$contents/Info.plist"

  mkdir -p "$resources/native/calmos_mic"
  cp -R "$work"/pam_calmos/build/mac/* "$work"/pam_calmos/{install,uninstall}-mac{,-auth}.sh "$resources/native/"
  cp -R "$work"/calmos_mic/build/mac/* "$work"/calmos_mic/{install,uninstall}-mac.sh "$resources/native/calmos_mic/"

  mkdir "$work/icon.iconset"
  for size in 16 32 128 256 512; do
    sips -z $size $size "$resources/icon.png" --out "$work/icon.iconset/icon_${size}x$size.png" >/dev/null
    sips -z $((size * 2)) $((size * 2)) "$resources/icon.png" --out "$work/icon.iconset/icon_${size}x$size@2x.png" >/dev/null
  done
  iconutil -c icns -o "$resources/icon.icns" "$work/icon.iconset"

  # A release has one certificate for all its versions: macOS ties what a person allowed to the signature.
  codesign --force --sign "${CALMOS_SIGN_IDENTITY:--}" ${CALMOS_SIGN_KEYCHAIN:+--keychain "$CALMOS_SIGN_KEYCHAIN"} "$out/CalmOS.app"
  codesign --verify --deep --strict "$out/CalmOS.app"
  ditto -c -k --sequesterRsrc --keepParent "$out/CalmOS.app" "$out/CalmOS-$version-$arch.zip"
}

package_linux() {
  local root=$work/deb arch needs
  local app=$root/opt/CalmOS
  arch=$(dpkg --print-architecture)
  build
  make_native pam_calmos linux

  # The Electron package's names and places, so this one updates it, and the dock, the login item and the file
  # managers' menus go on finding the program.
  put_resources "$app/resources"
  install -m 755 "$target/release/calmos" "$app/calmos-desktop"
  mkdir "$app/resources/native"
  cp "$work"/pam_calmos/build/linux/pam_calmos.so "$work"/pam_calmos/{install,uninstall}-linux.sh "$app/resources/native/"
  install -Dm 644 packaging/calmos.desktop "$root/usr/share/applications/calmos.desktop"
  install -Dm 644 crates/app/resources/icon.png "$root/usr/share/icons/hicolor/1024x1024/apps/calmos-desktop.png"

  # What the program links, what Rune opens by name as it starts, then what plays a phone's videos.
  mkdir "$work/debian"
  printf 'Source: calmos-desktop\n\nPackage: calmos-desktop\nArchitecture: any\n' >"$work/debian/control"
  needs=$(cd "$work" && dpkg-shlibdeps -O deb/opt/CalmOS/calmos-desktop | sed -n 's/^shlibs:Depends=//p')
  needs+=", libfontconfig1, libwayland-client0, libxcb1, libxkbcommon0, libxkbcommon-x11-0, xdg-utils"
  needs+=", gstreamer1.0-libav, gstreamer1.0-plugins-base, gstreamer1.0-plugins-good"

  mkdir "$root/DEBIAN"
  cat >"$root/DEBIAN/control" <<END
Package: calmos-desktop
Version: $version
Architecture: $arch
Maintainer: vkpdeveloper
Installed-Size: $(du -sk "$root/opt" | cut -f1)
Depends: $needs
Section: default
Priority: optional
Homepage: https://calmos.app
Description: CalmOS on your computer
END
  # Not in the package itself: the Electron package's postrm takes this link away after the new files are in place.
  cat >"$root/DEBIAN/postinst" <<'END'
#!/bin/sh
set -e
ln -sf /opt/CalmOS/calmos-desktop /usr/bin/calmos-desktop
END
  cat >"$root/DEBIAN/postrm" <<'END'
#!/bin/sh
set -e
[ "$1" = upgrade ] || rm -f /usr/bin/calmos-desktop
END
  chmod 755 "$root/DEBIAN/postinst" "$root/DEBIAN/postrm"
  dpkg-deb --root-owner-group --build "$root" "$out/CalmOS-$version-$arch.deb"
  # For the AppImage: see .github/workflows/companion-package.yml.
  mv "$app" "$out/CalmOS"
}

package_windows() {
  # With the C runtime inside: a new Windows does not have Visual C++'s.
  RUSTFLAGS="-C target-feature=+crt-static" build
  put_resources "$out/CalmOS/resources"
  cp "$target/release/calmos.exe" "$out/CalmOS/CalmOS.exe"
  # Git Bash has no zip, and Windows' own tar writes one.
  (cd "$out" && "$(cygpath -u "$SYSTEMROOT")/System32/tar.exe" -a -cf "CalmOS-$version-win-x64.zip" CalmOS)
}

case $(uname -s) in
  Darwin) package_mac ;;
  Linux) package_linux ;;
  MINGW* | MSYS*) package_windows ;;
  *) echo "CalmOS has no package for $(uname -s)." >&2; exit 1 ;;
esac
rm -rf "$work"
ls -l "$out"
