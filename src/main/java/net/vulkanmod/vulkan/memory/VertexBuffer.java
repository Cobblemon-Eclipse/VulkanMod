package net.vulkanmod.vulkan.memory;

import java.nio.ByteBuffer;
import net.vulkanmod.Initializer;

import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT;

public class VertexBuffer extends Buffer {
    private static int diagReadbackCount = 0;
    private static final int DIAG_READBACK_MAX = 30;

    public VertexBuffer(int size) {
        this(size, MemoryTypes.HOST_MEM);
    }

    public VertexBuffer(int size, MemoryType type) {
        super(VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, type);
        this.createBuffer(size);

    }

    public void copyToVertexBuffer(long vertexSize, long vertexCount, ByteBuffer byteBuffer) {
        int bufferSize = (int) (vertexSize * vertexCount);
//        long bufferSize = byteBuffer.limit();

        if(bufferSize > this.bufferSize - this.usedBytes) {
            resizeBuffer((this.bufferSize + bufferSize) * 2);
        }

        // Capture source position BEFORE copy (memcpy rewinds it)
        int srcPosBefore = byteBuffer.position();
        int srcLimBefore = byteBuffer.limit();

        this.type.copyToBuffer(this, bufferSize, byteBuffer);
        offset = usedBytes;
        usedBytes += bufferSize;

        // DIAGNOSTIC: readback from mapped memory and compare with source (entity stride=56 only)
        if (diagReadbackCount < DIAG_READBACK_MAX && bufferSize >= 12 && vertexSize == 56) {
            diagReadbackCount++;
            try {
                ByteBuffer mapped = this.data.getByteBuffer(0, (int) this.bufferSize);
                // Source was rewound by VUtil.memcpy, so position is 0
                float srcX = byteBuffer.getFloat(srcPosBefore);
                float srcY = byteBuffer.getFloat(srcPosBefore + 4);
                float srcZ = byteBuffer.getFloat(srcPosBefore + 8);
                float dstX = mapped.getFloat(offset);
                float dstY = mapped.getFloat(offset + 4);
                float dstZ = mapped.getFloat(offset + 8);
                boolean match = (Float.floatToRawIntBits(srcX) == Float.floatToRawIntBits(dstX) &&
                                 Float.floatToRawIntBits(srcY) == Float.floatToRawIntBits(dstY) &&
                                 Float.floatToRawIntBits(srcZ) == Float.floatToRawIntBits(dstZ));
                // Also dump raw bytes at src and dst for first 24 bytes
                StringBuilder srcRaw = new StringBuilder();
                StringBuilder dstRaw = new StringBuilder();
                int dumpLen = Math.min(24, bufferSize);
                for (int i = 0; i < dumpLen; i++) {
                    srcRaw.append(String.format("%02X ", byteBuffer.get(srcPosBefore + i) & 0xFF));
                    dstRaw.append(String.format("%02X ", mapped.get(offset + i) & 0xFF));
                }
                Initializer.LOGGER.info("[VTX_READBACK] stride={} vtxCount={} bufferId={} offset={} usedBytes={} bufSize={} " +
                    "srcPos={} srcLim={} copySize={} " +
                    "src=({},{},{}) dst=({},{},{}) match={}\n" +
                    "  srcRaw: {}\n  dstRaw: {}",
                    vertexSize, vertexCount, this.id, offset, usedBytes, this.bufferSize,
                    srcPosBefore, srcLimBefore, bufferSize,
                    srcX, srcY, srcZ, dstX, dstY, dstZ, match,
                    srcRaw.toString(), dstRaw.toString());
            } catch (Exception e) {
                Initializer.LOGGER.error("[VTX_READBACK] Error: {}", e.getMessage());
            }
        }

    }

    private void resizeBuffer(int newSize) {
        MemoryManager.getInstance().addToFreeable(this);
        this.createBuffer(newSize);

//        System.out.println("resized vertexBuffer to: " + newSize);
    }

}
