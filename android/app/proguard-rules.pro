# R8 keep 规则（release 最小化 APK 体积）
# ============================================================
# JS 接口：AutoGrader.Bridge 通过 addJavascriptInterface(..., "markingAndroid") 暴露给
# content.js 调用 window.markingAndroid.onImageChange/onFontSizeChange。R8 若改名/内联
# 类或方法，页面 JS 会调不到，评分链路静默失效——必须保留。
# 用 @JavascriptInterface 注解匹配（通用，新增 JS 接口类无需再改）。
-keepclasseswithmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# ZXing 二维码（扫码登录 QRCodeWriter.encode）：直接构造调用，非反射入口，调用图可达；
# 但 qrcode.encoder 内部用位图/字符集常量，保险起见保留 QR 编码相关包。
-keep class com.google.zxing.qrcode.** { *; }
-keep class com.google.zxing.common.** { *; }
