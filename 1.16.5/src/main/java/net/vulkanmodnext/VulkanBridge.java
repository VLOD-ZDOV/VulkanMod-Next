package net.vulkanmodnext;

import java.nio.ByteBuffer;

/**
 * Boundary between the game's LWJGL 3.2.2 classloader and the isolated
 * LWJGL 3.3.6 Vulkan/RT implementation in {@code net.vulkanmodnext.vkimpl}.
 */
public interface VulkanBridge {

    void init();

    boolean isReady();

    void ensureGlCapabilities();

    String gpuSummary();

    String gpuList();

    boolean isInteropCapable();

    int vramMegabytes();

    boolean canMultiDrawIndirect();

    boolean canDrawIndirectFirstInstance();

    void mirrorChunkBuffer(int slot, ByteBuffer data);

    boolean stageChunkBuffer(int slot, ByteBuffer data);

    void releaseChunkBuffer(int slot);

    void noteChunkLayer(int slot, boolean translucent);

    void stageChunkMaterials(int slot, int[] runs, int runCount);

    String chunkMirrorStats();

    void applySceneBloom(int sceneGlTexture);

    void applySceneOcclusion(int sceneGlTexture);

    boolean isSceneToneAvailable();

    void applySceneTone(int sceneGlTexture);

    void onWorldUnload();

    boolean drawsTranslucent();

    boolean drawsSprites();

    void updateSpriteTexture(int slot, int glTextureId);

    boolean submitSprites(ByteBuffer vertices, int vertexCount, int spriteSlot, float alphaCutoff);

    int spriteSlotForTexture(int glTextureId);

    boolean submitSprites(ByteBuffer vertices, int vertexCount, int spriteSlot,
                          float alphaCutoff, int overlay, boolean glint);

    void updateAtlasRegions(int[] header, int headerCount, int[] pixels, int pixelCount);

    void setMaterialSprites(int[] materials, float[] rects, int count);

    boolean isRayTracingEnabled();

    boolean isRayQuerySupported();

    boolean isRayTracingActive();

    boolean creaturesInStructure();

    String rayTracingStatus();

    boolean renderTerrainLayer(int layerOrdinal, int[] chunks, int chunkCount,
                               float[] mvp, double viewX, double viewY, double viewZ,
                               int fbWidth, int fbHeight);

    void updateAtlas(int atlasGlTextureId);

    void setLightmap(int lightmapGlTextureId);

    String terrainDiagnostics();

    void setSunDirection(float[] sun);

    void setFogState(float[] fog);

    void setRainStrength(float rain);

    void setSeaLevel(int level);

    void updateClouds(int glTexture, float height, float driftBlocks);

    void updateDynamicLights(float[] lights, int count);

    void updateCameraOffset(float[] offset);

    void updateViewMatrices(float[] modelView, float[] projection);

    int sharedColourTexture();

    boolean initInterop(int width, int height);

    int interopTextureId();

    void renderInteropFrame(float timeSeconds);

    void interopFrameDisplayed();

    void destroy();
}
