# 加固版打包

加固版包名是 `com.leapcontrol.personal.hardened`，不覆盖上游版。两者可以并存；旧版仍需单独退出登录或卸载。

## 签名与验证

先设置 `JAVA_HOME`（JDK 21）及 `ANDROID_HOME`，运行 `./gradlew :app:assembleRelease`。
`assembleRelease` 产出未签名 APK。为加固版创建独立的 PKCS#12 签名密钥；本机可保存为 `.signing/release.p12`（别名 `leapcontrol-hardened`），密码存放在仅自己可读的 `.signing/release-password`。不要分发或提交私钥和密码，后续更新保留同一把签名密钥。

```sh
tools="$ANDROID_HOME/build-tools/35.0.0"
mkdir -p release
"$tools/apksigner" sign --ks .signing/release.p12 --ks-key-alias leapcontrol-hardened \
  --ks-pass file:.signing/release-password --out release/LeapControl-hardened.apk \
  app/build/outputs/apk/release/LeapControl-2.4.4-security.1-personal.apk
"$tools/apksigner" verify --verbose --print-certs release/LeapControl-hardened.apk
shasum -a 256 release/LeapControl-hardened.apk
```

Android Gradle Plugin 先对 APK 做对齐，签名不需要再次改写 APK。假如已向设备安装同包名的 debug 构建，需先卸载 debug 构建才能安装独立签名的 Release。

## 使用边界

- 控车小组件接收器只允许应用自身和系统调用；桌面使用应用生成的不可变 `PendingIntent`。自定义小组件背景传递缩小的位图，不再公开提供原图。
- Android 禁止明文流量；主要零跑 API 只向零跑 HTTPS 域名发送且不跟随重定向。部分第三方 SDK 使用其自己的网络实现，不能仅凭此配置证明其全部行为。
- 数美二进制组件仍是登录依赖，仅在用户明确同意后运行。百度识别需要用户主动配置；地图仍向地图服务发送对应请求。没有上传或运行测试所用的真实账号数据。
