package net.vulkanmod.vulkan.shader.descriptor;

import net.vulkanmod.Initializer;
import org.lwjgl.system.MemoryUtil;

public class ManualUBO extends UBO {

    private long srcPtr;
    private int srcSize;

    private boolean update = true;

    // Diagnostic: track copy operations for UBO debugging
    private static int diagCopyCount = 0;
    private static final int DIAG_COPY_MAX = 5;

    // Diagnostic fields set externally to identify which shader this UBO belongs to
    private String diagShaderName = null;
    private int diagMvOffset = -1;   // byte offset of iris_ModelViewMat in source buffer
    private int diagProjOffset = -1; // byte offset of iris_ProjMat in source buffer

    public ManualUBO(int binding, int type, int size) {
        super(binding, type, size * 4, null);
    }

    /**
     * Set diagnostic info so ManualUBO can verify matrix data during update().
     * Call from ExtendedShader after creating the ManualUBO.
     */
    public void setDiagInfo(String shaderName, int mvOffset, int projOffset) {
        this.diagShaderName = shaderName;
        this.diagMvOffset = mvOffset;
        this.diagProjOffset = projOffset;
    }

    @Override
    public void update(long ptr) {
        if (update) {
            MemoryUtil.memCopy(this.srcPtr, ptr, this.srcSize);

            // Diagnostic: verify matrix data arrived correctly at destination
            if (diagShaderName != null && diagShaderName.contains("entities") && !diagShaderName.contains("shadow") && diagCopyCount < DIAG_COPY_MAX) {
                diagCopyCount++;
                StringBuilder sb = new StringBuilder();
                sb.append(String.format("[UBO_COPY_DIAG] ManualUBO.update() for '%s'\n", diagShaderName));
                sb.append(String.format("  srcPtr=0x%X, dstPtr=0x%X, srcSize=%d, uboAllocSize=%d\n",
                    srcPtr, ptr, srcSize, getSize()));

                // Read back iris_ModelViewMat from DESTINATION (GPU-mapped buffer)
                if (diagMvOffset >= 0 && diagMvOffset + 64 <= srcSize) {
                    sb.append("  iris_ModelViewMat at dst (after copy):\n");
                    for (int row = 0; row < 4; row++) {
                        sb.append("    [");
                        for (int col = 0; col < 4; col++) {
                            float val = MemoryUtil.memGetFloat(ptr + diagMvOffset + (col * 4 + row) * 4);
                            sb.append(String.format("%10.4f", val));
                            if (col < 3) sb.append(", ");
                        }
                        sb.append("]\n");
                    }
                    // Also check if it's all zeros (common failure mode)
                    boolean allZero = true;
                    for (int i = 0; i < 16; i++) {
                        if (MemoryUtil.memGetFloat(ptr + diagMvOffset + i * 4) != 0.0f) {
                            allZero = false;
                            break;
                        }
                    }
                    if (allZero) sb.append("  *** WARNING: iris_ModelViewMat is ALL ZEROS at destination! ***\n");
                } else {
                    sb.append(String.format("  iris_ModelViewMat: offset=%d OUT OF RANGE (srcSize=%d)\n",
                        diagMvOffset, srcSize));
                }

                // Read back iris_ProjMat from DESTINATION
                if (diagProjOffset >= 0 && diagProjOffset + 64 <= srcSize) {
                    sb.append("  iris_ProjMat at dst (after copy):\n");
                    for (int row = 0; row < 4; row++) {
                        sb.append("    [");
                        for (int col = 0; col < 4; col++) {
                            float val = MemoryUtil.memGetFloat(ptr + diagProjOffset + (col * 4 + row) * 4);
                            sb.append(String.format("%10.4f", val));
                            if (col < 3) sb.append(", ");
                        }
                        sb.append("]\n");
                    }
                    boolean allZero = true;
                    for (int i = 0; i < 16; i++) {
                        if (MemoryUtil.memGetFloat(ptr + diagProjOffset + i * 4) != 0.0f) {
                            allZero = false;
                            break;
                        }
                    }
                    if (allZero) sb.append("  *** WARNING: iris_ProjMat is ALL ZEROS at destination! ***\n");
                } else {
                    sb.append(String.format("  iris_ProjMat: offset=%d OUT OF RANGE (srcSize=%d)\n",
                        diagProjOffset, srcSize));
                }

                Initializer.LOGGER.info(sb.toString());
            }
        }
    }

    public void setSrc(long ptr, int size) {
        this.srcPtr = ptr;
        this.srcSize = size;
    }

    public long getSrcPtr() { return srcPtr; }
    public int getSrcSize() { return srcSize; }

    public void setUpdate(boolean update) {
        this.update = update;
    }
}
