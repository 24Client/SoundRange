package org.polyfrost.soundrange.client;

public interface SoundRangeChannel {
    int soundrange$getSource();

    int soundrange$getFilterId();

    void soundrange$setFilterId(int filterId);

    int soundrange$getSendFilterId();

    void soundrange$setSendFilterId(int sendFilterId);

    void soundrange$cleanupFilter();
}
