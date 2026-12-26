package org.linkja.matching;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Holds disjoint groups of {@code GlobalMatch} row IDs across alias matches and
 * rule matches. Uses {@code HashMap(750000, 0.90f)} and {@code HashSet} by
 * default to preserve group iteration order for golden tests.
 */
final class MatchGroups {

  private static final int DEFAULT_CAPACITY = 750000;
  private static final float DEFAULT_LOAD_FACTOR = 0.90f;

  private final Map<Integer, Set<Integer>> groups;
  private final Map<Integer, Integer> links;

  MatchGroups() {
    this(
        new HashMap<Integer, Set<Integer>>(DEFAULT_CAPACITY, DEFAULT_LOAD_FACTOR),
        new HashMap<Integer, Integer>(DEFAULT_CAPACITY, DEFAULT_LOAD_FACTOR));
  }

  MatchGroups(Map<Integer, Set<Integer>> groups, Map<Integer, Integer> links) {
    this.groups = groups;
    this.links = links;
  }

  void join(Collection<Integer> rowIds) {
    if (rowIds == null || rowIds.isEmpty()) {
      return;
    }
    Set<Integer> nextPatSet = new HashSet<Integer>(rowIds);
    Integer linkId = null;

    for (Integer nextPat : nextPatSet) {
      if (links.containsKey(nextPat)) {
        linkId = links.get(nextPat);
        break;
      }
    }
    if (linkId != null) {
      Set<Integer> otherLinkIds = new HashSet<Integer>();
      for (Integer nextPat : nextPatSet) {
        Integer tempLinkId = links.get(nextPat);
        if (tempLinkId != null && !tempLinkId.equals(linkId)) {
          otherLinkIds.add(tempLinkId);
        }
      }
      Set<Integer> movedPats = new HashSet<Integer>();
      for (Integer tempLinkId : otherLinkIds) {
        Set<Integer> removed = groups.remove(tempLinkId);
        if (removed != null) {
          movedPats.addAll(removed);
        }
      }
      Set<Integer> targetGroup = groups.get(linkId);
      nextPatSet.addAll(movedPats);
      targetGroup.addAll(nextPatSet);
      groups.put(linkId, targetGroup);
      saveLinks(linkId, nextPatSet);
      return;
    }

    linkId = nextPatSet.iterator().next();
    groups.put(linkId, nextPatSet);
    saveLinks(linkId, nextPatSet);
  }

  int size() {
    return groups.size();
  }

  ArrayList<Set<Integer>> drainGroups() {
    ArrayList<Set<Integer>> result = new ArrayList<Set<Integer>>(groups.size());
    result.addAll(groups.values());
    groups.clear();
    links.clear();
    return result;
  }

  private void saveLinks(Integer linkId, Set<Integer> patSet) {
    for (Integer patId : patSet) {
      links.put(patId, linkId);
    }
  }
}
