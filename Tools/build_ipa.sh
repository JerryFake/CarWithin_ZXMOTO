#!/usr/bin/env bash
# 构建未签名 iOS IPA（arm64 / iphoneos），可选嵌入 MFi 身份文件。
#
# 用法：
#   Tools/build_ipa.sh                        # Release，输出 dist/<名字>-unsigned.ipa
#   Tools/build_ipa.sh --debug                # Debug 配置
#   Tools/build_ipa.sh --identity <目录>      # 额外产出 with-identity 版本
#   TDS_BUILD_DIR=... TDS_DIST_DIR=... Tools/build_ipa.sh
#
# <目录> 需包含 certificate.p7b / leaf.cer / private.x963（见 README 中“带身份文件”的说明）。
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
config="Release"
identity=""

while (($#)); do
  case "$1" in
    --debug) config="Debug" ;;
    --release) config="Release" ;;
    --identity)
      identity="${2:-}"
      [[ -n "$identity" ]] || { echo "错误：--identity 需要一个目录参数" >&2; exit 2; }
      shift
      ;;
    -h|--help) sed -n '2,12p' "$0"; exit 0 ;;
    *) echo "错误：未知参数 $1" >&2; exit 2 ;;
  esac
  shift
done

build_dir="${TDS_BUILD_DIR:-$root/build}"
dist_dir="${TDS_DIST_DIR:-$root/dist}"
derived="$build_dir/DerivedData"

echo "==> 生成 Xcode 工程"
python3 "$root/Tools/generate_project.py" >/dev/null

echo "==> xcodebuild ($config / iphoneos)"
xcodebuild -project "$root/TDSCarKit.xcodeproj" -scheme TDSCarKit \
  -configuration "$config" -sdk iphoneos -destination 'generic/platform=iOS' \
  -derivedDataPath "$derived" \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" \
  build

app="$derived/Build/Products/$config-iphoneos/TDSCarKit.app"
[[ -d "$app" ]] || { echo "错误：找不到构建产物 $app" >&2; exit 1; }

version="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleShortVersionString' "$root/App/Info.plist")"
build="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleVersion' "$root/App/Info.plist")"
name="CarWithin-ZXMOTO-820R-$version-$build"

echo "==> 打包 IPA"
mkdir -p "$dist_dir"
payload="$build_dir/Payload"
rm -rf "$payload"
mkdir -p "$payload"
cp -R "$app" "$payload/TDSCarKit.app"
unsigned="$dist_dir/$name-unsigned.ipa"
rm -f "$unsigned"
# IPA 的 zip 根目录必须是 Payload/，不要用 ditto --keepParent。
(cd "$build_dir" && zip -qry "$unsigned" Payload)
echo "unsigned:      $unsigned"

if [[ -n "$identity" ]]; then
  with_identity="$dist_dir/$name-with-identity-unsigned.ipa"
  rm -f "$with_identity"
  echo "==> 嵌入身份文件"
  python3 "$root/Tools/embed_identity.py" "$unsigned" "$with_identity" "$identity"
  echo "with-identity: $with_identity"
fi

echo "==> SHA256"
(cd "$dist_dir" && shasum -a 256 ./*.ipa)
