package net.vulkanmod.mixin.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.ShaderInstance;
import net.vulkanmod.Initializer;
import net.vulkanmod.interfaces.ShaderMixed;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;

import net.vulkanmod.vulkan.shader.Pipeline;
import net.vulkanmod.vulkan.shader.PipelineState;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.interfaces.VertexFormatMixed;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

import java.nio.ByteBuffer;


@Mixin(BufferUploader.class)
public class BufferUploaderM {

    private static int diagSkipFormatCount = 0;
    private static int diagSkipPipelineCount = 0;
    private static int diagSkipRenderPassCount = 0;
    private static int diagVertexDumpCount = 0;
    private static final int DIAG_VERTEX_DUMP_MAX = 5;
    private static int diagPipelineStateCount = 0;
    private static final int DIAG_PIPELINE_STATE_MAX = 5;

    /**
     * @author
     */
    @Overwrite
    public static void reset() {}

    /**
     * @author
     */
    private static final boolean DIAG_SKIP_IRIS_DRAWS = false;
    // Skip non-entity Iris draws to isolate pane artifact source.
    // If artifacts disappear → sky/basic/textured shaders cause them, NOT entities.
    private static final boolean DIAG_SKIP_NON_ENTITY_IRIS = false;

    @Overwrite
    public static void drawWithShader(MeshData meshData) {
        RenderSystem.assertOnRenderThread();

        MeshData.DrawState parameters = meshData.drawState();

        Renderer renderer = Renderer.getInstance();

        if (parameters.vertexCount() > 0) {
            ShaderInstance shaderInstance = RenderSystem.getShader();

            // DIAGNOSTIC: skip only Iris ExtendedShader draws to isolate pane source
            if (DIAG_SKIP_IRIS_DRAWS && shaderInstance.getClass().getName().contains("ExtendedShader")) {
                meshData.close();
                return;
            }

            boolean isIrisShader = shaderInstance.getClass().getName().contains("ExtendedShader");

            // DIAGNOSTIC: skip non-entity Iris draws to isolate whether entities or other shaders cause panes
            // Phase 2: entity-only (NO shadow) to see if panes come from shadow pass
            if (DIAG_SKIP_NON_ENTITY_IRIS && isIrisShader) {
                String sName = shaderInstance.getName();
                if (sName == null || !sName.contains("entit")) {
                    meshData.close();
                    return;
                }
            }

            // Prevent drawing if formats don't match to avoid disturbing visual bugs
            if (shaderInstance.getVertexFormat() != parameters.format()) {
                if (isIrisShader && diagSkipFormatCount < 5) {
                    diagSkipFormatCount++;
                    Initializer.LOGGER.warn("[ENTITY_DIAG] Format mismatch for Iris shader '{}': shader={} mesh={} (skipping draw)",
                        shaderInstance.getName(),
                        shaderInstance.getVertexFormat(),
                        parameters.format());
                }
                meshData.close();
                return;
            }

            // Used to update legacy shader uniforms
            // TODO it would be faster to allocate a buffer from stack and set all values
            shaderInstance.apply();

            GraphicsPipeline pipeline = ((ShaderMixed)(shaderInstance)).getPipeline();

            if (pipeline == null) {
                if (isIrisShader && diagSkipPipelineCount < 5) {
                    diagSkipPipelineCount++;
                    Initializer.LOGGER.warn("[ENTITY_DIAG] Null pipeline for Iris shader '{}' (skipping draw)", shaderInstance.getName());
                }
                meshData.close();
                return;
            }

            // Ensure a render pass is active before drawing
            // (Iris's ExtendedShader.apply() starts a render pass via GlFramebuffer.bind() -
            //  if that failed, we must not attempt to draw)
            if (renderer.getBoundRenderPass() == null) {
                if (isIrisShader && diagSkipRenderPassCount < 5) {
                    diagSkipRenderPassCount++;
                    Initializer.LOGGER.warn("[ENTITY_DIAG] No render pass active for Iris shader '{}' (skipping draw)", shaderInstance.getName());
                }
                meshData.close();
                return;
            }

            VRenderSystem.setPrimitiveTopologyGL(parameters.mode().asGLMode);

            // DIAGNOSTIC: dump Vulkan pipeline state at entity draw time
            if (isIrisShader && diagPipelineStateCount < DIAG_PIPELINE_STATE_MAX) {
                String shaderName = shaderInstance.getName();
                if (shaderName != null && shaderName.contains("entities")) {
                    diagPipelineStateCount++;
                    int asmState = PipelineState.getAssemblyRasterState();
                    int topology = PipelineState.AssemblyRasterState.decodeTopology(asmState);
                    int polyMode = PipelineState.AssemblyRasterState.decodePolygonMode(asmState);
                    int cullMode = PipelineState.AssemblyRasterState.decodeCullMode(asmState);
                    int stride = parameters.format().getVertexSize();
                    int elemCount = parameters.format().getElements().size();
                    StringBuilder offsets = new StringBuilder();
                    for (int ei = 0; ei < elemCount; ei++) {
                        int off = ((VertexFormatMixed)(parameters.format())).getOffset(ei);
                        offsets.append(String.format(" [%d]=%d", ei, off));
                    }
                    Initializer.LOGGER.info("[PIPELINE_STATE_DIAG] shader='{}' topology={} polygonMode={} cullMode={} stride={} elemCount={} glMode={} drawMode={} offsets={}",
                        shaderName, topology, polyMode, cullMode, stride, elemCount, parameters.mode().asGLMode, parameters.mode(), offsets.toString());
                }
            }

            renderer.bindGraphicsPipeline(pipeline);

            // For Iris ExtendedShader: skip VTextureSelector.bindShaderTextures() because
            // ExtendedShader.apply() already handles all texture binding via ProgramSamplers.
            // VTextureSelector reads from RenderSystem.getShaderTexture() which doesn't have
            // Iris's custom samplers (shadow maps, gbuffer textures, PBR textures), so calling
            // it would overwrite correct bindings with wrong ones for indices 0-11.
            if (!isIrisShader) {
                VTextureSelector.bindShaderTextures(pipeline);
            }

            renderer.uploadAndBindUBOs(pipeline);

            // Let the GPU rasterizer handle near-plane clipping natively.
            // Software frustum culling was removed — it incorrectly culled sky quads
            // (sun/moon) and partial-visibility quads, causing invisible celestial bodies.

            // For Iris shaders with LINES mode: use non-indexed drawing.
            // VulkanMod's Drawer groups every 4 vertices into quads for LINES mode,
            // creating cross-connections between adjacent line segments via the
            // linesIndexBuffer (indices: i,i+1,i+2, i+3,i+2,i+1 per group of 4).
            // With LINE_LIST topology, the (i+2,i+1) pair creates a cross-line
            // between different line segments. The Iris line widening shader positions
            // each vertex pair at different screen locations, so these cross-lines
            // become screen-spanning artifacts.
            // DEBUG_LINES mode skips indexed drawing — each sequential vertex pair
            // is drawn as an independent line with LINE_LIST topology.
            // DIAGNOSTIC: Dump first few vertex positions for Iris entity draws
            if (isIrisShader && diagVertexDumpCount < DIAG_VERTEX_DUMP_MAX) {
                String shaderName = shaderInstance.getName();
                if (shaderName != null && (shaderName.contains("entities") || shaderName.contains("block_entity"))) {
                    diagVertexDumpCount++;
                    ByteBuffer vb = meshData.vertexBuffer();
                    int stride = parameters.format().getVertexSize();
                    int vtxCount = parameters.vertexCount();
                    int savedPos = vb.position();
                    int dumpCount = Math.min(8, vtxCount);
                    StringBuilder sb = new StringBuilder();
                    sb.append(String.format("[VERTEX_DIAG] shader='%s' vtxCount=%d stride=%d mode=%s format=%s\n",
                        shaderName, vtxCount, stride, parameters.mode(), parameters.format()));
                    for (int vi = 0; vi < dumpCount; vi++) {
                        int base = savedPos + vi * stride;
                        if (base + 12 <= vb.limit()) {
                            float x = vb.getFloat(base);
                            float y = vb.getFloat(base + 4);
                            float z = vb.getFloat(base + 8);
                            sb.append(String.format("  v[%d] pos=(%.4f, %.4f, %.4f)", vi, x, y, z));
                            // Also dump color (4 bytes at offset 12) and UV0 (2 floats at offset 16)
                            if (base + 24 <= vb.limit()) {
                                int color = vb.getInt(base + 12);
                                float u = vb.getFloat(base + 16);
                                float v = vb.getFloat(base + 20);
                                sb.append(String.format(" color=0x%08X uv0=(%.4f, %.4f)", color, u, v));
                            }
                            // Dump raw bytes for first vertex to see full layout
                            if (vi == 0) {
                                sb.append("\n    raw bytes: ");
                                int rawEnd = Math.min(base + stride, vb.limit());
                                for (int bi = base; bi < rawEnd; bi++) {
                                    sb.append(String.format("%02X ", vb.get(bi) & 0xFF));
                                }
                            }
                            sb.append("\n");
                        }
                    }
                    Initializer.LOGGER.info(sb.toString());
                }
            }

            VertexFormat.Mode drawMode = parameters.mode();
            if (isIrisShader && drawMode == VertexFormat.Mode.LINES) {
                drawMode = VertexFormat.Mode.DEBUG_LINES;
            }
            Renderer.getDrawer().draw(meshData.vertexBuffer(), drawMode, parameters.format(), parameters.vertexCount());
        }

        meshData.close();
    }

    /**
     * @author
     */
    @Overwrite
    public static void draw(MeshData meshData) {
        MeshData.DrawState parameters = meshData.drawState();

        if (parameters.vertexCount() > 0) {
            Renderer renderer = Renderer.getInstance();
            Pipeline pipeline = renderer.getBoundPipeline();
            renderer.uploadAndBindUBOs(pipeline);

            Renderer.getDrawer().draw(meshData.vertexBuffer(), parameters.mode(), parameters.format(), parameters.vertexCount());
        }

        meshData.close();
    }

}
