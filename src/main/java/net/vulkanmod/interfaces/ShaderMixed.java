package net.vulkanmod.interfaces;

import net.vulkanmod.vulkan.shader.GraphicsPipeline;

public interface ShaderMixed {

    GraphicsPipeline getPipeline();

    void setPipeline(GraphicsPipeline pipeline);
}
