package org.polyfrost.soundrange.client;

public interface SoundRangeChannel {
    int soundrange$getSource();

    int soundrange$getFilterId();

    void soundrange$setFilterId(int filterId);

    void soundrange$cleanupFilter();
}
