package app.openapk;

/**
 * 跑在 Shizuku / Dhizuku 特权进程里的安装桥。
 *
 * APK 以只读 ParcelFileDescriptor 传过去，由特权进程直接喂给 `pm install` 的 stdin，
 * 不落临时文件；返回 Bundle 里带 `exit`(int)、`out`(String)、`err`(String)，
 * 让调用方既能拿到 pm 的原始错误码，也能区分「通道本身断了」和「pm 拒绝了包」。
 */
interface IRemotePm {
    Bundle installFromDescriptor(in ParcelFileDescriptor apk, long apkSize, String sourcePackage) = 1;
}
