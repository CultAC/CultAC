package ac.cult.cultac.codec;

import ac.cult.shaded.vialib.api.data.MappingData;
import ac.cult.shaded.vialib.api.type.types.version.VersionedTypes;
import ac.cult.shaded.vialib.api.type.types.version.VersionedTypesHolder;
import ac.cult.shaded.vialib.protocol.AbstractSimpleProtocol;

/**
 * 26.4 values as the 26.3 values an older client is shown: registry IDs and tags, with {@link Content26_4}'s 26.3
 * entry for each one 26.3 lacks. The inverse of {@link Protocol26_3To26_4}, which owns the 26.4 types.
 */
final class Protocol26_4To26_3 extends AbstractSimpleProtocol {
    private final MappingData26_4 mappings = new MappingData26_4(false);
    private final TagRewriter26_4 tags = new TagRewriter26_4(this, mappings, false);

    /** Via's shared packet registrations need the packet types and rewriters this hop does not have. */
    @Override
    protected void applySharedRegistrations() {}

    @Override
    public MappingData getMappingData() {
        return mappings;
    }

    @Override
    public TagRewriter26_4 getTagRewriter() {
        return tags;
    }

    @Override
    public VersionedTypesHolder types() {
        return Protocol26_3To26_4.TYPES;
    }

    @Override
    public VersionedTypesHolder mappedTypes() {
        return VersionedTypes.V26_3;
    }
}
