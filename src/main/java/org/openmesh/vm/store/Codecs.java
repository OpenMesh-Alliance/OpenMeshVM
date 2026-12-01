package org.openmesh.vm.store;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

/**
 * Factory for the store's value and key codecs.
 *
 * <p>The fixed codecs ({@link #bytes()}, {@link #utf8()}, {@link #longValue()} and their
 * {@code *Keys()} counterparts) are stateless singletons and safe to share. {@link
 * #record(Class)} builds a reflection-based codec over a record's {@link RecordComponent}s,
 * validating component types once at construction and decoding through the canonical
 * constructor.</p>
 *
 * <p>A record component may be a primitive ({@code boolean, byte, short, int, long, float,
 * double, char}), a {@link String}, a {@code byte[]}, an enum, a {@link UUID}, or a nested
 * record. Any other component type is rejected at construction. A component must not be
 * {@code null}; a self-referential record is rejected because its nesting exceeds the depth
 * bound. Encoded bytes are opaque to the store and never bounded here.</p>
 */
public final class Codecs {

    /** Longest record nesting allowed before construction gives up; guards self-reference. */
    private static final int MAX_RECORD_DEPTH = 64;

    /** Presence byte written for every (non-null) record component. */
    private static final int PRESENT = 1;

    private static final BytesCodec BYTES = new BytesCodec();
    private static final Utf8Codec UTF8 = new Utf8Codec();
    private static final LongCodec LONG = new LongCodec();

    private Codecs() {
    }

    /**
     * Returns a codec whose values are raw byte arrays. Encoding and decoding copy the array,
     * so callers can never mutate an encoded or decoded value through a shared reference.
     */
    public static ValueCodec<byte[]> bytes() {
        return BYTES;
    }

    /** Returns a codec whose values are UTF-8 encoded strings. */
    public static ValueCodec<String> utf8() {
        return UTF8;
    }

    /** Returns a codec whose values are {@code long}s, encoded big-endian in 8 bytes. */
    public static ValueCodec<Long> longValue() {
        return LONG;
    }

    /**
     * Returns a codec over the record type {@code R}, encoding components in declaration order.
     *
     * @param <R> the record type
     * @param type the record class
     * @return a codec that round-trips instances of {@code type}
     * @throws NullPointerException if {@code type} is {@code null}
     * @throws IllegalArgumentException if {@code type} is not a record, has an unsupported
     *         component type, or nests records deeper than the depth bound
     */
    public static <R> ValueCodec<R> record(Class<R> type) {
        return new RecordValueCodec<>(type);
    }

    /** Returns a codec whose keys are raw byte arrays. */
    public static KeyCodec<byte[]> bytesKeys() {
        return BYTES;
    }

    /** Returns a codec whose keys are UTF-8 encoded strings. */
    public static KeyCodec<String> utf8Keys() {
        return UTF8;
    }

    /** Returns a codec whose keys are {@code long}s, encoded big-endian in 8 bytes. */
    public static KeyCodec<Long> longKeys() {
        return LONG;
    }

    private static final class BytesCodec implements ValueCodec<byte[]>, KeyCodec<byte[]> {
        @Override
        public byte[] encode(byte[] value) {
            return Objects.requireNonNull(value, "value").clone();
        }

        @Override
        public byte[] decode(byte[] data) {
            return Objects.requireNonNull(data, "data").clone();
        }
    }

    private static final class Utf8Codec implements ValueCodec<String>, KeyCodec<String> {
        @Override
        public byte[] encode(String value) {
            return Objects.requireNonNull(value, "value").getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public String decode(byte[] data) {
            return new String(Objects.requireNonNull(data, "data"), StandardCharsets.UTF_8);
        }
    }

    private static final class LongCodec implements ValueCodec<Long>, KeyCodec<Long> {
        @Override
        public byte[] encode(Long value) {
            Objects.requireNonNull(value, "value");
            long v = value;
            byte[] bytes = new byte[Long.BYTES];
            for (int i = Long.BYTES - 1; i >= 0; i--) {
                bytes[i] = (byte) v;
                v >>>= 8;
            }
            return bytes;
        }

        @Override
        public Long decode(byte[] data) {
            Objects.requireNonNull(data, "data");
            if (data.length != Long.BYTES) {
                throw new IllegalArgumentException(
                        "long must be " + Long.BYTES + " bytes, got " + data.length);
            }
            long value = 0L;
            for (byte b : data) {
                value = (value << 8) | (b & 0xffL);
            }
            return value;
        }
    }

    private static final class RecordValueCodec<R> implements ValueCodec<R> {

        private final Class<R> type;
        private final RecordShape shape;

        RecordValueCodec(Class<R> type) {
            this.type = Objects.requireNonNull(type, "type");
            this.shape = RecordShape.build(type, 0);
        }

        @Override
        public byte[] encode(R value) {
            Objects.requireNonNull(value, "value");
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(buffer)) {
                shape.encode(value, out);
            } catch (IOException e) {
                throw new IllegalStateException("unexpected IO error encoding record", e);
            }
            return buffer.toByteArray();
        }

        @Override
        public R decode(byte[] data) {
            Objects.requireNonNull(data, "data");
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
            try {
                Object result = shape.decode(in);
                if (in.available() != 0) {
                    throw new IllegalArgumentException("record bytes have trailing data");
                }
                return type.cast(result);
            } catch (EOFException e) {
                throw new IllegalArgumentException("record bytes are truncated", e);
            } catch (IOException e) {
                throw new IllegalStateException("unexpected IO error decoding record", e);
            }
        }
    }

    /** The validated shape of one record type: its components, codecs, and constructor. */
    private static final class RecordShape {

        private final Class<?> type;
        private final Constructor<?> constructor;
        private final RecordComponent[] components;
        private final ComponentCodec[] codecs;

        private RecordShape(Class<?> type, int depth) {
            if (!type.isRecord()) {
                throw new IllegalArgumentException("not a record type: " + type.getName());
            }
            if (depth > MAX_RECORD_DEPTH) {
                throw new IllegalArgumentException(
                        "record nesting exceeds the depth bound of " + MAX_RECORD_DEPTH);
            }
            this.type = type;
            this.components = type.getRecordComponents();
            this.codecs = new ComponentCodec[components.length];
            Class<?>[] parameterTypes = new Class<?>[components.length];
            for (int i = 0; i < components.length; i++) {
                RecordComponent component = components[i];
                Class<?> componentType = component.getType();
                parameterTypes[i] = componentType;
                this.codecs[i] = ComponentCodec.forType(componentType, component.getName(), depth);
            }
            try {
                this.constructor = type.getDeclaredConstructor(parameterTypes);
            } catch (NoSuchMethodException e) {
                throw new IllegalArgumentException(
                        "no canonical constructor for record " + type.getName(), e);
            }
        }

        static RecordShape build(Class<?> type, int depth) {
            return new RecordShape(type, depth);
        }

        void encode(Object record, DataOutputStream out) throws IOException {
            for (int i = 0; i < components.length; i++) {
                Object value = read(components[i], record);
                if (value == null) {
                    throw new IllegalArgumentException(
                            "record component must not be null: " + components[i].getName());
                }
                out.writeByte(PRESENT);
                codecs[i].encode(value, out);
            }
        }

        Object decode(DataInputStream in) throws IOException {
            Object[] arguments = new Object[components.length];
            for (int i = 0; i < components.length; i++) {
                int presence = in.read();
                if (presence != PRESENT) {
                    throw new IllegalArgumentException(
                            "record component " + components[i].getName()
                                    + " has unexpected presence byte " + presence);
                }
                arguments[i] = codecs[i].decode(in);
            }
            try {
                return constructor.newInstance(arguments);
            } catch (ReflectiveOperationException e) {
                throw new IllegalArgumentException(
                        "cannot construct record " + type.getName(), e);
            }
        }

        private static Object read(RecordComponent component, Object record) {
            try {
                return component.getAccessor().invoke(record);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(
                        "cannot read record component " + component.getName(), e);
            }
        }
    }

    /** How one component is encoded and decoded, resolved from its {@link Class} once. */
    private static final class ComponentCodec {

        private enum Kind {
            BOOLEAN, BYTE, SHORT, INT, LONG, FLOAT, DOUBLE, CHAR,
            STRING, BYTES, ENUM, UUID, RECORD,
        }

        private final Kind kind;
        private final Class<?> enumType;
        private final RecordShape shape;

        private ComponentCodec(Kind kind, Class<?> enumType, RecordShape shape) {
            this.kind = kind;
            this.enumType = enumType;
            this.shape = shape;
        }

        static ComponentCodec forType(Class<?> type, String name, int depth) {
            if (type.isPrimitive()) {
                return new ComponentCodec(kindOfPrimitive(type), null, null);
            }
            if (type == String.class) {
                return new ComponentCodec(Kind.STRING, null, null);
            }
            if (type == byte[].class) {
                return new ComponentCodec(Kind.BYTES, null, null);
            }
            if (type == UUID.class) {
                return new ComponentCodec(Kind.UUID, null, null);
            }
            if (type.isEnum()) {
                return new ComponentCodec(Kind.ENUM, type, null);
            }
            if (type.isRecord()) {
                return new ComponentCodec(Kind.RECORD, null, RecordShape.build(type, depth + 1));
            }
            throw new IllegalArgumentException(
                    "unsupported record component type for " + name + ": " + type.getName());
        }

        void encode(Object value, DataOutputStream out) throws IOException {
            switch (kind) {
                case BOOLEAN -> out.writeBoolean((Boolean) value);
                case BYTE -> out.writeByte((Byte) value);
                case SHORT -> out.writeShort((Short) value);
                case INT -> out.writeInt((Integer) value);
                case LONG -> out.writeLong((Long) value);
                case FLOAT -> out.writeInt(Float.floatToIntBits((Float) value));
                case DOUBLE -> out.writeLong(Double.doubleToLongBits((Double) value));
                case CHAR -> out.writeChar((Character) value);
                case STRING -> writeUtf8(out, (String) value);
                case BYTES -> writeBytes(out, (byte[]) value);
                case ENUM -> writeUtf8(out, ((Enum<?>) value).name());
                case UUID -> {
                    UUID uuid = (UUID) value;
                    out.writeLong(uuid.getMostSignificantBits());
                    out.writeLong(uuid.getLeastSignificantBits());
                }
                case RECORD -> shape.encode(value, out);
            }
        }

        Object decode(DataInputStream in) throws IOException {
            return switch (kind) {
                case BOOLEAN -> {
                    int flag = in.read();
                    if (flag != 0 && flag != 1) {
                        throw new IllegalArgumentException("invalid boolean value: " + flag);
                    }
                    yield flag == 1;
                }
                case BYTE -> in.readByte();
                case SHORT -> in.readShort();
                case INT -> in.readInt();
                case LONG -> in.readLong();
                case FLOAT -> Float.intBitsToFloat(in.readInt());
                case DOUBLE -> Double.longBitsToDouble(in.readLong());
                case CHAR -> in.readChar();
                case STRING -> readUtf8(in);
                case BYTES -> readBytes(in);
                case ENUM -> enumConstant(enumType, readUtf8(in));
                case UUID -> new UUID(in.readLong(), in.readLong());
                case RECORD -> shape.decode(in);
            };
        }

        private static Kind kindOfPrimitive(Class<?> type) {
            if (type == boolean.class) {
                return Kind.BOOLEAN;
            }
            if (type == byte.class) {
                return Kind.BYTE;
            }
            if (type == short.class) {
                return Kind.SHORT;
            }
            if (type == int.class) {
                return Kind.INT;
            }
            if (type == long.class) {
                return Kind.LONG;
            }
            if (type == float.class) {
                return Kind.FLOAT;
            }
            if (type == double.class) {
                return Kind.DOUBLE;
            }
            if (type == char.class) {
                return Kind.CHAR;
            }
            throw new IllegalArgumentException("unsupported primitive type: " + type.getName());
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private static Object enumConstant(Class<?> enumType, String name) {
            try {
                return Enum.valueOf((Class) enumType, name);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(
                        "unknown enum constant \"" + name + "\" for " + enumType.getName());
            }
        }
    }

    private static void writeUtf8(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readUtf8(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > in.available()) {
            throw new IllegalArgumentException("UTF-8 length out of bounds: " + length);
        }
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void writeBytes(DataOutputStream out, byte[] value) throws IOException {
        out.writeInt(value.length);
        out.write(value);
    }

    private static byte[] readBytes(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > in.available()) {
            throw new IllegalArgumentException("byte array length out of bounds: " + length);
        }
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return bytes;
    }
}
