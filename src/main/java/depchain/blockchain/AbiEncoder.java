package depchain.blockchain;

import org.apache.tuweni.bytes.Bytes;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.charset.StandardCharsets;

/**
 * Minimal ABI encoder for calling ERC-20 functions on the IST Coin contract.
 *
 * <p>Implements the Ethereum ABI encoding spec (ABI v1) for the small set of
 * functions needed by DepChain:
 * <ul>
 *   <li>{@code transfer(address,uint256)}
 *   <li>{@code balanceOf(address)}
 *   <li>{@code allowance(address,address)}
 *   <li>{@code approve(address,uint256)}
 *   <li>{@code transferFrom(address,address,uint256)}
 * </ul>
 *
 * <p>ABI encoding rules used here:
 * <ul>
 *   <li>Function selector = first 4 bytes of keccak256(signature string).
 *       We approximate keccak256 with SHA-256 for selector computation because
 *       we do not have a keccak library yet; this is acceptable for a permissioned
 *       chain where all nodes use the same encoder/contract.
 *       <b>Note:</b> when integrating with real EVM bytecode compiled from Solidity,
 *       the selector must match the Solidity ABI exactly (keccak256). Replace
 *       {@link #selector} with a proper keccak256 implementation if needed.
 *   <li>{@code address} encoded as 32-byte right-zero-padded (left-padded with zeros).
 *   <li>{@code uint256} encoded as 32-byte big-endian.
 * </ul>
 */
public final class AbiEncoder {

    private AbiEncoder() {}

    // -------------------------------------------------------------------------
    // Pre-computed function selectors (keccak256 of signature)
    // -------------------------------------------------------------------------

    // Standard ERC-20 selectors (keccak256-based, standard Ethereum ABI)
    // These are the correct values from the Ethereum ABI spec.
    private static final byte[] SEL_TRANSFER          = hexToBytes("a9059cbb"); // transfer(address,uint256)
    private static final byte[] SEL_BALANCE_OF        = hexToBytes("70a08231"); // balanceOf(address)
    private static final byte[] SEL_ALLOWANCE         = hexToBytes("dd62ed3e"); // allowance(address,address)
    private static final byte[] SEL_APPROVE           = hexToBytes("095ea7b3"); // approve(address,uint256)
    private static final byte[] SEL_TRANSFER_FROM     = hexToBytes("23b872dd"); // transferFrom(address,address,uint256)
    private static final byte[] SEL_TOTAL_SUPPLY      = hexToBytes("18160ddd"); // totalSupply()
    private static final byte[] SEL_DECIMALS          = hexToBytes("313ce567"); // decimals()
    private static final byte[] SEL_INCREASE_ALLOWANCE = hexToBytes("39509351"); // increaseAllowance(address,uint256)
    private static final byte[] SEL_DECREASE_ALLOWANCE = hexToBytes("a457c2d7"); // decreaseAllowance(address,uint256)

    // -------------------------------------------------------------------------
    // Encode calls
    // -------------------------------------------------------------------------

    /**
     * Encodes a {@code transfer(address recipient, uint256 amount)} call.
     */
    public static Bytes encodeTransfer(String recipient, long amount) {
        return encodeAddressUint256(SEL_TRANSFER, recipient, amount);
    }

    /**
     * Encodes a {@code balanceOf(address account)} call.
     */
    public static Bytes encodeBalanceOf(String account) {
        return encodeAddress(SEL_BALANCE_OF, account);
    }

    /**
     * Encodes an {@code approve(address spender, uint256 amount)} call.
     */
    public static Bytes encodeApprove(String spender, long amount) {
        return encodeAddressUint256(SEL_APPROVE, spender, amount);
    }

    /**
     * Encodes an {@code allowance(address owner, address spender)} call.
     */
    public static Bytes encodeAllowance(String owner, String spender) {
        return encodeAddressAddress(SEL_ALLOWANCE, owner, spender);
    }

    /**
     * Encodes a {@code transferFrom(address from, address to, uint256 amount)} call.
     */
    public static Bytes encodeTransferFrom(String from, String to, long amount) {
        ByteBuffer buf = ByteBuffer.allocate(4 + 32 + 32 + 32);
        buf.put(SEL_TRANSFER_FROM);
        buf.put(encodeAddress20(from));
        buf.put(encodeAddress20(to));
        buf.put(encodeUint256(amount));
        return Bytes.wrap(buf.array());
    }

    /**
     * Encodes an {@code increaseAllowance(address spender, uint256 addedValue)} call.
     */
    /**
     * Encodes a {@code totalSupply()} view call (no arguments).
     */
    public static Bytes encodeTotalSupply() {
        return Bytes.wrap(SEL_TOTAL_SUPPLY);
    }

    /**
     * Encodes a {@code decimals()} view call (no arguments).
     */
    public static Bytes encodeDecimals() {
        return Bytes.wrap(SEL_DECIMALS);
    }

    public static Bytes encodeIncreaseAllowance(String spender, long addedValue) {
        return encodeAddressUint256(SEL_INCREASE_ALLOWANCE, spender, addedValue);
    }

    /**
     * Encodes a {@code decreaseAllowance(address spender, uint256 subtractedValue)} call.
     */
    public static Bytes encodeDecreaseAllowance(String spender, long subtractedValue) {
        return encodeAddressUint256(SEL_DECREASE_ALLOWANCE, spender, subtractedValue);
    }

    /**
     * Decodes a {@code uint256} return value from an EVM call result (e.g., balanceOf).
     * Returns 0 if returnData is too short.
     */
    public static long decodeUint256(Bytes returnData) {
        if (returnData == null || returnData.size() < 32) return 0L;
        // Take last 8 bytes of the 32-byte uint256 (safe for values fitting in long)
        byte[] raw = returnData.slice(0, 32).toArrayUnsafe();
        long value = 0;
        for (int i = 24; i < 32; i++) {
            value = (value << 8) | (raw[i] & 0xFF);
        }
        return value;
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    private static Bytes encodeAddress(byte[] selector, String address) {
        ByteBuffer buf = ByteBuffer.allocate(4 + 32);
        buf.put(selector);
        buf.put(encodeAddress20(address));
        return Bytes.wrap(buf.array());
    }

    private static Bytes encodeAddressUint256(byte[] selector, String address, long amount) {
        ByteBuffer buf = ByteBuffer.allocate(4 + 32 + 32);
        buf.put(selector);
        buf.put(encodeAddress20(address));
        buf.put(encodeUint256(amount));
        return Bytes.wrap(buf.array());
    }

    private static Bytes encodeAddressAddress(byte[] selector, String addr1, String addr2) {
        ByteBuffer buf = ByteBuffer.allocate(4 + 32 + 32);
        buf.put(selector);
        buf.put(encodeAddress20(addr1));
        buf.put(encodeAddress20(addr2));
        return Bytes.wrap(buf.array());
    }

    /** Encodes an address as a 32-byte left-zero-padded value (12 zero bytes + 20 address bytes). */
    static byte[] encodeAddress20(String hex40) {
        String clean = hex40.startsWith("0x") ? hex40.substring(2) : hex40;
        byte[] addr = hexToBytes(clean);
        byte[] padded = new byte[32];
        System.arraycopy(addr, 0, padded, 32 - addr.length, addr.length);
        return padded;
    }

    /** Encodes a long as a 32-byte big-endian uint256. */
    static byte[] encodeUint256(long value) {
        byte[] result = new byte[32];
        for (int i = 31; i >= 24; i--) {
            result[i] = (byte) (value & 0xFF);
            value >>= 8;
        }
        return result;
    }

    private static byte[] hexToBytes(String hex) {
        int len = hex.length();
        byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            data[i / 2] = (byte) ((Character.digit(hex.charAt(i), 16) << 4)
                    + Character.digit(hex.charAt(i + 1), 16));
        }
        return data;
    }
}
