package com.jbvpn.app.guard;

/**
 * JNI-мост к libjbguard.so.
 *
 * Имена методов обязаны совпадать с символами в jbg_guard.c
 * (Java_com_jbvpn_app_guard_NativeGuard_*), поэтому класс и методы нельзя
 * переименовывать — в proguard-rules.pro они в -keep.
 *
 * Почему проверки не в Kotlin: любой `if` в байткоде легко вырезать одним
 * патчем smali. Здесь Java передаёт только сырые байты (dex, сертификат) и
 * получает вердикт, а подпись для сервера считается ключом, зашитым в .so.
 */
public final class NativeGuard {

    private NativeGuard() {}

    static {
        System.loadLibrary("jbguard");
    }

    /** Битовая маска среды: 1 — отладчик, 2 — хукинг, 4 — рут, 8 — модуль не загрузился. */
    public static native int envFlags();

    /** sha256 переданных байтов (считается в C). */
    public static native byte[] sha256(byte[] data);

    /** 0 — артефакты совпали; 1 — изменён classes.dex; 2 — не та подпись; 3 — и то, и другое. */
    public static native int verifyArtifacts(byte[] dex, byte[] certDer);

    /** HMAC-SHA256(payload) ключом из .so; пустая строка, если среда или артефакты «грязные». */
    public static native String sign(String payload, int artifactsFlags);
}
