package net.vulkanmod.mixin.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.ShaderInstance;
import net.vulkanmod.Initializer;
import net.vulkanmod.interfaces.ShaderMixed;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;

import net.vulkanmod.vulkan.shader.Pipeline;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

@Mixin(BufferUploader.class)
public class BufferUploaderM {

    // Diagnostic counters for entity rendering debugging
    private static int diagDrawCount = 0;
    private static int diagSkipFormatCount = 0;
    private static int diagSkipPipelineCount = 0;
    private static int diagSkipRenderPassCount = 0;

    /**
     * @author
     */
    @Overwrite
    public static void reset() {}

    /**
     * @author
     */
    @Overwrite
    public static void drawWithShader(MeshData meshData) {
        RenderSystem.assertOnRenderThread();

        MeshData.DrawState parameters = meshData.drawState();

        Renderer renderer = Renderer.getInstance();

        if (parameters.vertexCount() > 0) {
            ShaderInstance shaderInstance = RenderSystem.getShader();

            boolean isIrisShader = shaderInstance.getClass().getName().contains("ExtendedShader");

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

            if (isIrisShader && diagDrawCount < 3) {
                diagDrawCount++;
                Initializer.LOGGER.info("[ENTITY_DIAG] Drawing with Iris shader '{}': vertices={} format={} pipeline={}",
                    shaderInstance.getName(), parameters.vertexCount(), parameters.format(), pipeline);
            }

            Renderer.getDrawer().draw(meshData.vertexBuffer(), parameters.mode(), parameters.format(), parameters.vertexCount());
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
