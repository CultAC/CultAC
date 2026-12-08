package ac.cult.cultac.cloud.capture;

/** The client's chunk packets' ids in one protocol CultAC knows, each -1 where CultAC has none. */
public record ChunkIds(int levelChunk, int blockUpdate, int sectionUpdate, int forget) {}
