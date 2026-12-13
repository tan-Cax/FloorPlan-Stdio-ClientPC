package com.example.clientpc.ifc;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/**
 * IFC GlobalId 使用 22 位 64 进制字符串。
 * 这里用种子哈希生成稳定且唯一的 GlobalId，保证同一项目重复导出结果一致。
 */
final class IfcGuid {

    private static final char[] CHARS =
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz_$".toCharArray();

    private IfcGuid() {
    }

    static String of(String seed) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(seed.getBytes(StandardCharsets.UTF_8));
            BigInteger value = new BigInteger(1, Arrays.copyOf(digest, 16));
            char[] result = new char[22];
            for (int i = result.length - 1; i >= 0; i--) {
                result[i] = CHARS[value.and(BigInteger.valueOf(63)).intValue()];
                value = value.shiftRight(6);
            }
            return new String(result);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", ex);
        }
    }
}
