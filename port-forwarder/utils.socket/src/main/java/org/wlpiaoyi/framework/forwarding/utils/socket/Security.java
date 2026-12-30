package org.wlpiaoyi.framework.forwarding.utils.socket;

import lombok.SneakyThrows;
import org.wlpiaoyi.framework.utils.MapUtils;
import org.wlpiaoyi.framework.utils.StringUtils;
import org.wlpiaoyi.framework.utils.ValueUtils;
import org.wlpiaoyi.framework.utils.data.ReaderUtils;
import org.wlpiaoyi.framework.utils.security.AesCipher;
import org.wlpiaoyi.framework.utils.security.RsaCipher;

import java.io.IOException;

/**
 * 仅用于兼容 legacy-v1 的 RSA + AES 帧载荷处理。
 * <p>
 * 输出格式：{@code [64-byte RSA加密后的AESKey] + [AES加密后的数据]}。
 * {@code type=0} 使用部署方提供的私钥（response），{@code type=1} 使用配对的公钥（request）。
 */
public class Security {

    /** RSA 加密器 */
    private final RsaCipher rasE;
    /** RSA 解密器 */
    private final RsaCipher rasD;

    /**
     * 构造 Security 实例。
     *
     * @param type 密钥类型：0 表示使用私钥；1 表示使用公钥
     */
    @SneakyThrows
    public Security(int type) {
        // 若配置尚未加载，主动加载一次
        if (ForwardUtils.getCONFIG_MAP() == null) {
            try {
                ForwardUtils.loadMap(type == 0 ? ForwardUtils.ConfigSide.TUNNEL_RESPONSE : ForwardUtils.ConfigSide.TUNNEL_REQUEST);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
        if (type == 0) {
            // 私钥侧：rasE 用私钥加密，rasD 用私钥解密
            String key = ReaderUtils.loadString(MapUtils.getString(ForwardUtils.getCONFIG_MAP(), "privateKey"), null);
            this.rasE = RsaCipher.build(0, 512).setPrivateKey(key).loadConfig();
            this.rasD = RsaCipher.build(1, 512).setPrivateKey(key).loadConfig();
        } else {
            // 公钥侧：rasD 用公钥解密，rasE 用公钥加密
            String key = ReaderUtils.loadString(MapUtils.getString(ForwardUtils.getCONFIG_MAP(), "publicKey"), null);
            this.rasD = RsaCipher.build(0, 512).setPublicKey(key).loadConfig();
            this.rasE = RsaCipher.build(1, 512).setPublicKey(key).loadConfig();
        }
    }

    /** 使用 rasE 对字节数组进行 RSA 加密 */
    private byte[] rsaEncrypt(byte[] bytes) {
        return this.rasE.encrypt(bytes);
    }

    /** 使用 rasD 对字节数组进行 RSA 解密 */
    private byte[] rsaDecrypt(byte[] bytes) {
        return this.rasD.decrypt(bytes);
    }

    /**
     * 对数据进行 RSA+AES 混合加密。
     *
     * @param bytes  原始数据
     * @param offset 数据起始偏移
     * @param len    数据长度
     * @return 加密后的字节数组（前 64 字节为 RSA 加密后的 AES 密钥，后续为 AES 密文）
     */
    @SneakyThrows
    public byte[] encrypt(byte[] bytes, int offset, int len) {
        // 生成随机 AES 密钥（32 字符的十六进制 UUID → 16 字节）
        byte[] aesKey = ValueUtils.hexToBytes(StringUtils.getUUID32());
        // 用 RSA 加密 AES 密钥
        byte[] eKey = this.rsaEncrypt(aesKey);
        // 用 AES 加密业务数据
        AesCipher aes = AesCipher.build().setKey(ValueUtils.bytesToHex(aesKey)).loadConfig();
        byte[] eData = aes.encrypt(bytes, offset, len);
        // 拼接：RSA密钥(64B) + AES密文
        byte[] res = new byte[eKey.length + eData.length];
        System.arraycopy(eKey, 0, res, 0, eKey.length);
        System.arraycopy(eData, 0, res, eKey.length, eData.length);
        return res;
    }

    /**
     * 对数据进行 RSA+AES 混合解密。
     *
     * @param bytes  加密后的字节数组（前 64 字节为 RSA 加密后的 AES 密钥）
     * @param offset 数据起始偏移
     * @param len    数据总长度
     * @return 解密后的原始字节数组
     */
    @SneakyThrows
    public byte[] decrypt(byte[] bytes, int offset, int len) {
        // 拆分前 64 字节为 RSA 加密后的 AES 密钥
        byte[] eKey = new byte[64];
        System.arraycopy(bytes, offset, eKey, 0, eKey.length);
        // 剩余部分为 AES 密文
        byte[] eData = new byte[len - eKey.length];
        System.arraycopy(bytes, offset + eKey.length, eData, 0, eData.length);
        // RSA 解密得到 AES 密钥
        String key = ValueUtils.bytesToHex(this.rsaDecrypt(eKey));
        // AES 解密得到原始数据
        AesCipher aes = AesCipher.build().setKey(key).loadConfig();
        return aes.decrypt(eData);
    }
}
