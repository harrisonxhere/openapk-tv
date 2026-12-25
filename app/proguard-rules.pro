# Shizuku / Dhizuku 会按 ComponentName 里的原始类名在特权进程里反射实例化
# RemotePmService，并调用 AIDL Stub；R8 一旦改名或删掉 Stub，release 包就会 ClassNotFoundException。
-keep class app.openapk.RemotePmService { *; }
-keep class app.openapk.IRemotePm { *; }
-keep class app.openapk.IRemotePm$Stub { *; }
-keep class app.openapk.IRemotePm$Stub$Proxy { *; }
