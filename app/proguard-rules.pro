# 웹 화면에서 부르는 함수 이름은 바꾸지 않는다
-keepclassmembers class com.sj.writeapp.MainActivity$Bridge { @android.webkit.JavascriptInterface <methods>; }
-keepattributes JavascriptInterface
