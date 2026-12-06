# LaPlace List · Android 客户端

基于 **Kotlin + Jetpack Compose + Material 3** 构建的原生 Android 客户端，依赖同级仓库 `../../LaPlace-DesignSystem/android/laplace-ui`（`:laplace-ui`）。

## 环境要求

- **JDK**：OpenJDK 17
- **Android SDK**：`compileSdk = 35`、`minSdk = 26`、`targetSdk = 35`
- **同级依赖仓库**：将 `LaPlace-DesignSystem` 与 `LaPlace-List` 克隆在同一父目录下：

```bash
mkdir LaPlace && cd LaPlace
git clone https://github.com/LaPlaceMidori/LaPlace-DesignSystem.git
git clone https://github.com/LaPlaceMidori/LaPlace-List.git
```

配置环境变量（如未通过 Android Studio 自动识别）：

```bash
export JAVA_HOME="/path/to/jdk-17"
export ANDROID_HOME="/path/to/android-sdk"
export PATH="$JAVA_HOME/bin:$PATH"
```

## 运行单元测试与源码编译

```bash
cd LaPlace-List/android

# 运行 JVM 单元测试
./gradlew testDebugUnitTest --no-daemon

# 一键运行单测并编译 Release APK（产物输出至 ../build/LaPlace-List-Android.apk）
./build_apk.sh
```

## 通过 ADB 安装到手机

```bash
adb devices
adb install -r "../build/LaPlace-List-Android.apk"
```

> 若存在多个 ADB 设备或无线调试连接，请通过 `adb -s <设备序列号> install -r ...` 指定设备。
