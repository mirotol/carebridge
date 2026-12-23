package io.github.mirotol.carebridge.messaging;

import java.util.Map;

/**
 * How many messages arrived in some time, by who sent them.
 *
 * @param known   by the name of the source. One that has sent nothing is missing
 * @param unknown those that name no configured source, or whose header cannot be read. Those that nobody has read yet
 *                are in neither, because their source is not known yet
 */
public record CountsBySource(Map<String, MessageCounts> known, MessageCounts unknown) {

    public CountsBySource {
        known = Map.copyOf(known);
    }

    public MessageCounts of(String source) {
        return known.getOrDefault(source, MessageCounts.NONE);
    }
}
