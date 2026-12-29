#!/usr/bin/env bash
# Run from the repository root on x86-64 Linux with JDK 21 and the Android SDK.
# Requires curl, squashfs-tools and desktop-file-utils.
set -euo pipefail
# The AppImage runtime, pinned: a dated release of AppImage/type2-runtime (never `continuous`, which changes) and
# its SHA-256. Change both lines together.
runtime_url=https://github.com/AppImage/type2-runtime/releases/download/20251108/runtime-x86_64
runtime_sha256=2fca8b443c92510f1483a883f60061ad09b46b978b2631c807cd873a47ec260d
[[ $(uname -sm) == 'Linux x86_64' ]]
bash ./gradlew :desktopApp:desktopTest :desktopApp:createDistributable
out="$PWD/desktopApp/build/appimage"
mkdir -p "$out"
work=$(mktemp -d "$out/stage.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
app="$work/AppDir"
mkdir -p "$app"
images=(desktopApp/build/compose/binaries/main/app/*/)
[[ ${#images[@]} == 1 ]]
cp -a "${images[0]}" "$app/encly"
mapfile -t bins < <(find "$app/encly/bin" -maxdepth 1 -type f -executable)
[[ ${#bins[@]} == 1 ]]
launcher=$(basename "${bins[0]}")
[[ $launcher =~ ^[a-zA-Z0-9_-]+$ ]]
test -f "$app/encly/lib/runtime/legal/java.base/LICENSE"
cp LICENSE "$app/"
cp desktopApp/packaging/icons/icon.png "$app/encly.png"
ln -s encly.png "$app/.DirIcon"
cat > "$app/encly.desktop" <<'EOF'
[Desktop Entry]
Name=Encly
Comment=Offline encrypted notes and tasks
Type=Application
Exec=AppRun
Icon=encly
Terminal=false
Categories=Office;
EOF
desktop-file-validate "$app/encly.desktop"
printf '#!/bin/sh\nexec "$(dirname "$0")/encly/bin/%s" "$@"\n' "$launcher" > "$app/AppRun"
chmod 755 "$app/AppRun"
cd "$work"
curl -fsSL --retry 3 "$runtime_url" -o runtime
echo "$runtime_sha256  runtime" | sha256sum -c -
file=Encly-x86_64.AppImage
mksquashfs AppDir payload -noappend -all-root -comp gzip -no-progress
cat runtime payload > "$file"
chmod 755 "$file"
./"$file" --appimage-extract >/dev/null
test -x squashfs-root/AppRun
test -x "squashfs-root/encly/bin/$launcher"
diff -qr --no-dereference AppDir squashfs-root
sha256sum "$file" > "$file.sha256"
mv "$file" "$file.sha256" "$out/"
echo "Built $out/$file"
