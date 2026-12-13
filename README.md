# pukeygoddess-pet-android

《酒鬼女神的酒诡》女主角 **樊醺儿** 的安卓桌宠，贴在**屏幕四条边**上绕圈爬。

这是 [NagasakiS0y0/pukeygoddess-pet](https://github.com/NagasakiS0y0/pukeygoddess-pet)（.NET 10 WPF，Windows）的 **Android 重写版**，
不是原项目的编译产物 —— WPF 和 Win32/DWM 在安卓上不存在，所以界面与系统交互层全部重写，**素材与帧表沿用原作**。

## 效果

- 沿屏幕四周连续爬行：底边 → 右边 → 顶边 → 左边 → 回到起点
- 转角自动换向，左右两边身体转 90°，顶边倒挂 180°
- 轻点她 → 随机播「喝酒 / 敬酒 / 口渴」动画
- 按住拖走 → 跟着手指移动，松手自由落体，落地弹一下继续爬
- 登场 / 退场动画
- 大小（屏幕高度的 8%~40%）、爬行速度（20~400 px/s）可调

## 安装

1. 下载 Release 里的 `桌宠樊醺儿.apk`
2. 安装（允许一次“未知来源”）
3. 打开 App → 点「打开「显示在其他应用上层」权限」→ 允许
4. 回到 App → 点「让她出来」

收起：通知栏那条常驻通知，或 App 内点「收起来」。

## 已知限制

| 限制 | 原因 |
|---|---|
| 只能贴**屏幕**四边，贴不到其他 App 窗口边缘 | Android 不允许应用查询其他应用的窗口位置 |
| 没有音乐律动 / 摇晃窗口掉落 | 原版依赖 WASAPI 环回与窗口拖动事件，安卓无对应接口 |
| 不支持横竖屏切换后重排 | 服务启动时按当前屏幕尺寸算好，旋转屏幕需收起再放出 |

## 自己构建

需要 Termux（或其他带 JDK 的环境）+ `aapt2`、`d8`、`apksigner`。

```bash
# 把 Android SDK 的 android.jar 放到 lib/ 下（本项目不附带，体积 130MB）
mkdir -p lib && cp /path/to/android.jar lib/

bash build.sh
# → 桌宠樊醺儿.apk
```

打包流程：`aapt2 compile/link` 编资源 → `javac` 编 Java → `d8` 生成 dex →
塞进 APK → `apksigner` 签名。不需要 Android Studio、不需要 gradle。

签名自备 keystore：

```bash
keytool -genkeypair -keystore keystore.jks -alias pet \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass android -keypass android -dname "CN=pet"
```

## 目录

```
AndroidManifest.xml
src/com/dsh/pet/
├── MainActivity.java   设置页：权限、开关、大小、速度
├── PetService.java     前台服务 + 悬浮窗宿主
├── PetView.java        爬行 / 动画 / 触摸
└── Clip.java           序列帧
assets/
├── clips.json          18 段动画的帧尺寸与每帧时长
└── clips/*.png         雪碧图
build.sh
```

## 素材与版权

- **代码**：MIT（本仓库）
- **角色与图像素材**：来自 [pukeygoddess-pet](https://github.com/NagasakiS0y0/pukeygoddess-pet)，角色「樊醺儿」版权归游戏《酒鬼女神的酒诡》及其权利方所有。
  本项目仅作个人桌面装饰用途，请勿用于商业分发。如权利人要求，会移除相关素材。

## 致谢

- 原项目：[NagasakiS0y0/pukeygoddess-pet](https://github.com/NagasakiS0y0/pukeygoddess-pet)
