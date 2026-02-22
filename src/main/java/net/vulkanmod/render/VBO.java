package net.vulkanmod.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.renderer.ShaderInstance;
import net.vulkanmod.interfaces.ShaderMixed;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.memory.AutoIndexBuffer;
import net.vulkanmod.vulkan.memory.IndexBuffer;
import net.vulkanmod.vulkan.memory.MemoryTypes;
import net.vulkanmod.vulkan.memory.VertexBuffer;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.Pipeline;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import org.joml.Matrix4f;

import java.nio.ByteBuffer;

@Environment(EnvType.CLIENT)
public class VBO {
    private VertexBuffer vertexBuffer;
    private IndexBuffer indexBuffer;

    private int indexCount;
    private int vertexCount;
    private VertexFormat.Mode mode;

    private boolean autoIndexed = false;

    // Sky rendering diagnostics — log first N VBO draws per frame
    private static int skyLogCount = 0;
    private static final int SKY_LOG_MAX = 30; // total draws to log across all frames

    public VBO() {}

    public void upload(MeshData meshData) {
        MeshData.DrawState parameters = meshData.drawState();

        this.indexCount = parameters.indexCount();
        this.vertexCount = parameters.vertexCount();
        this.mode = parameters.mode();

        this.uploadVertexBuffer(parameters, meshData.vertexBuffer());
        this.uploadIndexBuffer(meshData.indexBuffer());

        meshData.close();
    }

    private void uploadVertexBuffer(MeshData.DrawState parameters, ByteBuffer data) {
        if (data != null) {
            if (this.vertexBuffer != null)
                this.vertexBuffer.freeBuffer();

            this.vertexBuffer = new VertexBuffer(data.remaining(), MemoryTypes.GPU_MEM);
            this.vertexBuffer.copyToVertexBuffer(parameters.format().getVertexSize(), parameters.vertexCount(), data);
        }
    }

    public void uploadIndexBuffer(ByteBuffer data) {
        if (data == null) {

            AutoIndexBuffer autoIndexBuffer;
            switch (this.mode) {
                case TRIANGLE_FAN -> {
                    autoIndexBuffer = Renderer.getDrawer().getTriangleFanIndexBuffer();
                    this.indexCount = AutoIndexBuffer.DrawType.getTriangleStripIndexCount(this.vertexCount);
                }
                case TRIANGLE_STRIP, LINE_STRIP -> {
                    autoIndexBuffer = Renderer.getDrawer().getTriangleStripIndexBuffer();
                    this.indexCount = AutoIndexBuffer.DrawType.getTriangleStripIndexCount(this.vertexCount);
                }
                case QUADS -> {
                    autoIndexBuffer = Renderer.getDrawer().getQuadsIndexBuffer();
                }
                case LINES -> {
                    autoIndexBuffer = Renderer.getDrawer().getLinesIndexBuffer();
                }
                case DEBUG_LINE_STRIP -> {
                    autoIndexBuffer = Renderer.getDrawer().getDebugLineStripIndexBuffer();
                }
                case TRIANGLES, DEBUG_LINES -> {
                    autoIndexBuffer = null;
                }
                default -> throw new IllegalStateException("Unexpected draw mode: %s".formatted(this.mode));
            }

            if (this.indexBuffer != null && !this.autoIndexed)
                this.indexBuffer.freeBuffer();

            if (autoIndexBuffer != null) {
                autoIndexBuffer.checkCapacity(this.vertexCount);
                this.indexBuffer = autoIndexBuffer.getIndexBuffer();
            }

            this.autoIndexed = true;

        } else {
            if (this.indexBuffer != null)
                this.indexBuffer.freeBuffer();

            this.indexBuffer = new IndexBuffer(data.remaining(), MemoryTypes.GPU_MEM);
            this.indexBuffer.copyBuffer(data);
        }

    }

    public void drawWithShader(Matrix4f MV, Matrix4f P, ShaderInstance shader) {
        if (this.indexCount != 0) {
            RenderSystem.assertOnRenderThread();

            RenderSystem.setShader(() -> shader);

            // Set RenderSystem model-view to the passed MV so that Iris ExtendedShader
            // picks up the correct camera rotation for iris_ModelViewMat.
            // Do NOT set the projection — ExtendedShader.apply() has its own infinity fix
            // that correctly rebuilds iris_ProjMat from FOV. Setting it to the CapturedState
            // projection (which may have wrong values from early-frame FOV computation)
            // would override that fix.
            Matrix4f savedMV = new Matrix4f(RenderSystem.getModelViewMatrix());
            RenderSystem.getModelViewMatrix().set(MV);

            ((ShaderMixed) shader).updateUniformsOnly();

            GraphicsPipeline pipeline = ((ShaderMixed) shader).getPipeline();

            // Diagnostic: log VBO draws to track sky rendering
            if (skyLogCount < SKY_LOG_MAX) {
                skyLogCount++;
                String shaderClass = shader.getClass().getSimpleName();
                String shaderName = "?";
                try { shaderName = shader.getName(); } catch (Exception ignored) {}
                boolean pipelineNull = (pipeline == null);
                Renderer r = Renderer.getInstance();
                boolean renderPassNull = (r.getBoundRenderPass() == null);
                // MV matrix: col0.x, col1.y indicate camera rotation (should NOT be 1,1 for rotated camera)
                float mv00 = MV.m00(), mv11 = MV.m11(), mv01 = MV.m01(), mv10 = MV.m10();
                org.slf4j.LoggerFactory.getLogger("VBO").info(
                    "[VBO_DRAW] #{} shader={} class={} pipeline={} renderPass={} idxCnt={} MV[00={} 11={} 01={} 10={}]",
                    skyLogCount, shaderName, shaderClass,
                    pipelineNull ? "NULL" : "OK",
                    renderPassNull ? "NULL" : "OK",
                    this.indexCount,
                    String.format("%.3f", mv00), String.format("%.3f", mv11),
                    String.format("%.3f", mv01), String.format("%.3f", mv10));
            }

            if (pipeline == null) {
                RenderSystem.getModelViewMatrix().set(savedMV);
                return;
            }

            drawWithShader(MV, P, pipeline);

            RenderSystem.getModelViewMatrix().set(savedMV);
        }
    }

    public void drawWithShader(Matrix4f MV, Matrix4f P, GraphicsPipeline pipeline) {
        if (this.indexCount != 0) {
            RenderSystem.assertOnRenderThread();

            Renderer renderer = Renderer.getInstance();
            if (renderer.getBoundRenderPass() == null) {
                if (skyLogCount <= SKY_LOG_MAX) {
                    org.slf4j.LoggerFactory.getLogger("VBO").warn(
                        "[VBO_DRAW] SKIPPED draw (no render pass) pipeline={}", pipeline);
                }
                return;
            }

            VRenderSystem.applyMVP(MV, P);

            VRenderSystem.setPrimitiveTopologyGL(this.mode.asGLMode);

            renderer.bindGraphicsPipeline(pipeline);
            VTextureSelector.bindShaderTextures(pipeline);
            renderer.uploadAndBindUBOs(pipeline);

            if (this.indexBuffer != null)
                Renderer.getDrawer().drawIndexed(this.vertexBuffer, this.indexBuffer, this.indexCount);
            else
                Renderer.getDrawer().draw(this.vertexBuffer, this.vertexCount);

            VRenderSystem.applyMVP(RenderSystem.getModelViewMatrix(), RenderSystem.getProjectionMatrix());

        }
    }

    public void draw() {
        if (this.indexCount != 0) {
            RenderSystem.assertOnRenderThread();

            Renderer renderer = Renderer.getInstance();
            Pipeline pipeline = renderer.getBoundPipeline();
            renderer.uploadAndBindUBOs(pipeline);

            Renderer.getDrawer().drawIndexed(this.vertexBuffer, this.indexBuffer, this.indexCount);
        }
    }

    public void close() {
        if (this.vertexCount <= 0)
            return;

        this.vertexBuffer.freeBuffer();
        this.vertexBuffer = null;

        if (!this.autoIndexed) {
            this.indexBuffer.freeBuffer();
            this.indexBuffer = null;
        }

        this.vertexCount = 0;
        this.indexCount = 0;
    }

}
