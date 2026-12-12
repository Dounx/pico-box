// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox.adb;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Pure-Java implementation of BoringSSL's SPAKE2 over Ed25519 (spake25519.cc)
 * compatible with Android 11+ Wireless ADB Pairing ({@code pairing_auth.cpp}).
 */
public final class Spake25519 {

    public static final int ROLE_ALICE = 0;
    public static final int ROLE_BOB = 1;

    // Field prime p = 2^255 - 19
    private static final BigInteger P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
    // Prime subgroup order l = 2^252 + 27742317777372353535851937790883648493
    private static final BigInteger L = BigInteger.ONE.shiftLeft(252)
            .add(new BigInteger("27742317777372353535851937790883648493"));
    private static final BigInteger TWO = BigInteger.valueOf(2);
    // Curve constant d = -121665 / 121666 mod p
    private static final BigInteger D = BigInteger.valueOf(-121665)
            .multiply(BigInteger.valueOf(121666).modInverse(P))
            .mod(P);
    private static final BigInteger TWO_D = D.shiftLeft(1).mod(P);
    // sqrt(-1) = 2^((p-1)/4) mod p
    private static final BigInteger SQRT_M1 = TWO.modPow(
            P.subtract(BigInteger.ONE).shiftRight(2), P);
    // (p - 5) / 8
    private static final BigInteger P_MINUS_5_DIV_8 = P.subtract(BigInteger.valueOf(5)).shiftRight(3);

    // Ed25519 base point B
    private static final Point B = Point.fromAffine(
            new BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202"),
            new BigInteger("46316835694926478169428394003475163141307993866256225615783033603165251855960"));

    // BoringSSL SPAKE2 fixed generator M (encoded: 5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e)
    static final Point M = Point.fromAffine(
            new BigInteger("31406539342727633121250288103050113562375374900226415211311216773867585644232"),
            new BigInteger("21177308356423958466833845032658859666296341766942662650232962324899758529114"));

    // BoringSSL SPAKE2 fixed generator N (encoded: 10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778)
    static final Point N = Point.fromAffine(
            new BigInteger("49918732221787544735331783592030787422991506689877079631459872391322455579424"),
            new BigInteger("54629554431565467720832445949441049581317094546788069926228343916274969994000"));

    private final int role;
    private final byte[] myName;
    private final byte[] theirName;

    private BigInteger privateKey;
    private BigInteger passwordScalar;
    private byte[] passwordHash;
    private byte[] myMsg;
    private boolean msgGenerated = false;
    private boolean keyGenerated = false;

    public Spake25519(int role, byte[] myName, byte[] theirName) {
        this.role = role;
        this.myName = Arrays.copyOf(myName, myName.length);
        this.theirName = Arrays.copyOf(theirName, theirName.length);
    }

    /** Generates our 32-byte SPAKE2 public message. Can be called once. */
    public byte[] generateMsg(byte[] password) {
        if (msgGenerated) {
            throw new IllegalStateException("SPAKE2 message already generated");
        }
        SecureRandom rng = new SecureRandom();
        byte[] randBytes = new byte[64];
        rng.nextBytes(randBytes);
        // Match BoringSSL: x25519_sc_reduce(rand64), then left_shift_3 (multiply by cofactor 8)
        BigInteger priv = fromLittleEndianUnsigned(randBytes).mod(L);
        privateKey = priv.shiftLeft(3);

        // password_hash = SHA-512(password)
        passwordHash = sha512(password);
        // password_scalar = reduce(password_hash) + cofactor-clearing multiples of L
        BigInteger w = fromLittleEndianUnsigned(passwordHash).mod(L);
        if (w.testBit(0)) {
            w = w.add(L);
        }
        if (w.testBit(1)) {
            w = w.add(L.shiftLeft(1));
        }
        if (w.testBit(2)) {
            w = w.add(L.shiftLeft(2));
        }
        passwordScalar = w;

        // P* = privateKey * B + passwordScalar * (M if Alice else N)
        Point p = B.scalarMult(privateKey);
        Point mask = (role == ROLE_ALICE ? M : N).scalarMult(passwordScalar);
        Point pStar = p.add(mask);

        myMsg = pStar.encode();
        msgGenerated = true;
        return Arrays.copyOf(myMsg, myMsg.length);
    }

    /** Processes peer's 32-byte SPAKE2 message and derives the 64-byte shared key. */
    public byte[] processMsg(byte[] theirMsg) {
        if (!msgGenerated || keyGenerated) {
            throw new IllegalStateException("Invalid SPAKE2 state");
        }
        if (theirMsg == null || theirMsg.length != 32) {
            throw new IllegalArgumentException("Invalid peer SPAKE2 message length");
        }
        Point qStar = Point.decode(theirMsg);

        // Unmask: Q = Q* - passwordScalar * (N if Alice else M)
        Point peersMask = (role == ROLE_ALICE ? N : M).scalarMult(passwordScalar);
        Point q = qStar.add(peersMask.negate());

        // DH shared point = privateKey * Q
        byte[] dhShared = q.scalarMult(privateKey).encode();

        // Transcript hash = SHA-512(len64_le || item ...)
        MessageDigest sha = newSha512();
        if (role == ROLE_ALICE) {
            updateWithLengthPrefix(sha, myName);
            updateWithLengthPrefix(sha, theirName);
            updateWithLengthPrefix(sha, myMsg);
            updateWithLengthPrefix(sha, theirMsg);
        } else {
            updateWithLengthPrefix(sha, theirName);
            updateWithLengthPrefix(sha, myName);
            updateWithLengthPrefix(sha, theirMsg);
            updateWithLengthPrefix(sha, myMsg);
        }
        updateWithLengthPrefix(sha, dhShared);
        updateWithLengthPrefix(sha, passwordHash);

        keyGenerated = true;
        return sha.digest();
    }

    private static void updateWithLengthPrefix(MessageDigest sha, byte[] data) {
        byte[] lenLe = ByteBuffer.allocate(8)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putLong(data.length)
                .array();
        sha.update(lenLe);
        sha.update(data);
    }

    private static MessageDigest newSha512() {
        try {
            return MessageDigest.getInstance("SHA-512");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError("SHA-512 unavailable", e);
        }
    }

    private static byte[] sha512(byte[] data) {
        return newSha512().digest(data);
    }

    private static BigInteger fromLittleEndianUnsigned(byte[] le) {
        byte[] be = new byte[le.length];
        for (int i = 0; i < le.length; i++) {
            be[i] = le[le.length - 1 - i];
        }
        return new BigInteger(1, be);
    }

    static byte[] toLittleEndian32(BigInteger v) {
        byte[] out = new byte[32];
        byte[] be = v.toByteArray();
        int srcPos = be.length - 1;
        for (int i = 0; i < 32 && srcPos >= 0; i++, srcPos--) {
            out[i] = be[srcPos];
        }
        return out;
    }

    /** Extended twisted Edwards coordinates (X, Y, Z, T) on Ed25519. */
    static final class Point {
        static final Point IDENTITY = new Point(
                BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO);

        final BigInteger X;
        final BigInteger Y;
        final BigInteger Z;
        final BigInteger T;

        Point(BigInteger x, BigInteger y, BigInteger z, BigInteger t) {
            this.X = x;
            this.Y = y;
            this.Z = z;
            this.T = t;
        }

        static Point fromAffine(BigInteger x, BigInteger y) {
            BigInteger xm = x.mod(P);
            BigInteger ym = y.mod(P);
            return new Point(xm, ym, BigInteger.ONE, xm.multiply(ym).mod(P));
        }

        Point negate() {
            return new Point(
                    X.signum() == 0 ? BigInteger.ZERO : P.subtract(X),
                    Y,
                    Z,
                    T.signum() == 0 ? BigInteger.ZERO : P.subtract(T));
        }

        /** Complete unified addition on Ed25519 (valid for all points including doubling/identity). */
        Point add(Point o) {
            BigInteger a = Y.subtract(X).multiply(o.Y.subtract(o.X)).mod(P);
            BigInteger b = Y.add(X).multiply(o.Y.add(o.X)).mod(P);
            BigInteger c = TWO_D.multiply(T).mod(P).multiply(o.T).mod(P);
            BigInteger d = TWO.multiply(Z).mod(P).multiply(o.Z).mod(P);
            BigInteger e = b.subtract(a).mod(P);
            BigInteger f = d.subtract(c).mod(P);
            BigInteger g = d.add(c).mod(P);
            BigInteger h = b.add(a).mod(P);
            BigInteger x3 = e.multiply(f).mod(P);
            BigInteger y3 = g.multiply(h).mod(P);
            BigInteger t3 = e.multiply(h).mod(P);
            BigInteger z3 = f.multiply(g).mod(P);
            return new Point(x3, y3, z3, t3);
        }

        Point scalarMult(BigInteger k) {
            Point res = IDENTITY;
            Point cur = this;
            int bits = k.bitLength();
            for (int i = 0; i < bits; i++) {
                if (k.testBit(i)) {
                    res = res.add(cur);
                }
                cur = cur.add(cur);
            }
            return res;
        }

        byte[] encode() {
            BigInteger zInv = Z.modInverse(P);
            BigInteger x = X.multiply(zInv).mod(P);
            BigInteger y = Y.multiply(zInv).mod(P);
            byte[] out = toLittleEndian32(y);
            if (x.testBit(0)) {
                out[31] |= (byte) 0x80;
            }
            return out;
        }

        static Point decode(byte[] bytes) {
            if (bytes.length != 32) {
                throw new IllegalArgumentException("Expected 32-byte Ed25519 point");
            }
            boolean xSign = (bytes[31] & 0x80) != 0;
            byte[] yBytes = Arrays.copyOf(bytes, 32);
            yBytes[31] &= 0x7f;
            BigInteger y = fromLittleEndianUnsigned(yBytes);
            if (y.compareTo(P) >= 0) {
                throw new IllegalArgumentException("Invalid Ed25519 y coordinate");
            }
            BigInteger y2 = y.multiply(y).mod(P);
            BigInteger u = y2.subtract(BigInteger.ONE).mod(P);
            BigInteger v = D.multiply(y2).add(BigInteger.ONE).mod(P);

            // RFC 8032 / BoringSSL candidate square root: x = u * v^3 * (u * v^7)^((p-5)/8)
            BigInteger v3 = v.multiply(v).mod(P).multiply(v).mod(P);
            BigInteger v7 = v3.multiply(v3).mod(P).multiply(v).mod(P);
            BigInteger x = u.multiply(v3).mod(P)
                    .multiply(u.multiply(v7).mod(P).modPow(P_MINUS_5_DIV_8, P))
                    .mod(P);

            BigInteger vx2 = v.multiply(x).mod(P).multiply(x).mod(P);
            if (!vx2.equals(u)) {
                if (vx2.equals(P.subtract(u).mod(P))) {
                    x = x.multiply(SQRT_M1).mod(P);
                } else {
                    throw new IllegalArgumentException("Point is not on Ed25519 curve");
                }
            }
            if (x.signum() == 0 && xSign) {
                throw new IllegalArgumentException("Non-canonical zero x sign");
            }
            if (x.testBit(0) != xSign) {
                x = P.subtract(x).mod(P);
            }
            return fromAffine(x, y);
        }
    }
}
