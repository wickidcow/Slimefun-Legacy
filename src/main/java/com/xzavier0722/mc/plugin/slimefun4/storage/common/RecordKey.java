package com.xzavier0722.mc.plugin.slimefun4.storage.common;

import io.github.bakedlibs.dough.collections.Pair;
import java.util.AbstractSequentialList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.ListIterator;
import java.util.Objects;
import java.util.Set;
import javax.annotation.Nonnull;
import javax.annotation.ParametersAreNonnullByDefault;

public class RecordKey extends ScopeKey {
    public enum MatchMode {
        LEGACY,
        EXACT,
        PREFIX
    }

    /** An immutable condition, including whether its text is a legacy pattern or a literal. */
    public record Criterion(FieldKey field, String value, MatchMode mode) {
        public Criterion {
            Objects.requireNonNull(mode, "mode");
            if (mode != MatchMode.LEGACY) {
                Objects.requireNonNull(field, "field");
                Objects.requireNonNull(value, "value");
            }
        }
    }

    private final Set<FieldKey> fields;
    private final List<Criterion> conditions;
    private final List<Criterion> criteriaView;
    private final List<Pair<FieldKey, String>> conditionView;
    private boolean literalConditions;
    private volatile String strKey = "";
    private volatile boolean changed = true;
    private boolean unique = false;

    @ParametersAreNonnullByDefault
    public RecordKey(DataScope scope) {
        this(scope, Collections.emptySet());
    }

    @ParametersAreNonnullByDefault
    public RecordKey(DataScope scope, Set<FieldKey> fields) {
        this(scope, fields, Collections.emptyList());
    }

    @ParametersAreNonnullByDefault
    public RecordKey(DataScope scope, Set<FieldKey> fields, List<Pair<FieldKey, String>> conditions) {
        super(scope);
        // Own both collections even when a caller supplies an empty or immutable input.
        this.fields = fields.isEmpty() ? new HashSet<>() : new HashSet<>(fields);
        this.conditions = new LinkedList<>();
        conditions.forEach(condition -> this.conditions.add(
                condition == null
                        ? null
                        : new Criterion(condition.getFirstValue(), condition.getSecondValue(), MatchMode.LEGACY)));
        this.criteriaView = Collections.unmodifiableList(this.conditions);
        this.conditionView = Collections.unmodifiableList(new ConditionView(this.conditions));
    }

    @ParametersAreNonnullByDefault
    public void addField(FieldKey field) {
        fields.add(field);
        changed = true;
    }

    @Nonnull
    public Set<FieldKey> getFields() {
        return Collections.unmodifiableSet(fields);
    }

    @ParametersAreNonnullByDefault
    public void addCondition(FieldKey key, String val) {
        conditions.add(new Criterion(key, val, MatchMode.LEGACY));
        changed = true;
    }

    @ParametersAreNonnullByDefault
    public void addCondition(FieldKey key, boolean val) {
        addCondition(key, val ? "1" : "0");
    }

    /** Adds a case-sensitive literal value, without interpreting SQL wildcard characters. */
    @ParametersAreNonnullByDefault
    public void addExactCondition(FieldKey key, String val) {
        addLiteralCondition(key, val, MatchMode.EXACT);
    }

    /**
     * Adds a case-sensitive literal prefix. The caller supplies every delimiter, including any
     * semicolon separating a world name from a chunk or location coordinate.
     */
    @ParametersAreNonnullByDefault
    public void addPrefixCondition(FieldKey key, String val) {
        addLiteralCondition(key, val, MatchMode.PREFIX);
    }

    private void addLiteralCondition(FieldKey key, String val, MatchMode mode) {
        conditions.add(new Criterion(key, val, mode));
        literalConditions = true;
        changed = true;
    }

    public boolean hasConditions() {
        return !conditions.isEmpty();
    }

    public boolean hasLiteralConditions() {
        return literalConditions;
    }

    /** Returns a live, unmodifiable list whose non-null criteria are immutable. */
    @Nonnull
    public List<Criterion> getCriteria() {
        return criteriaView;
    }

    /**
     * Returns the historical detached-pair view for legacy-only keys. Adapters must use
     * {@link #getCriteria()} to handle literal conditions without losing their match mode.
     *
     * @throws IllegalStateException if this key contains a literal condition
     */
    @Nonnull
    public List<Pair<FieldKey, String>> getConditions() {
        requireLegacyConditions();
        return conditionView;
    }

    private void requireLegacyConditions() {
        if (literalConditions) {
            throw new IllegalStateException("Literal record conditions require the typed criterion API");
        }
    }

    private static Pair<FieldKey, String> copyCondition(Criterion condition) {
        return condition == null ? null : new Pair<>(condition.field(), condition.value());
    }

    /**
     * Retains the historical live, structurally read-only list while detaching mutable pairs.
     * Iteration delegates to the linked list, avoiding repeated indexed traversal.
     */
    private final class ConditionView extends AbstractSequentialList<Pair<FieldKey, String>> {
        private final List<Criterion> source;

        private ConditionView(List<Criterion> source) {
            this.source = source;
        }

        @Override
        public int size() {
            requireLegacyConditions();
            return source.size();
        }

        @Override
        public List<Pair<FieldKey, String>> subList(int fromIndex, int toIndex) {
            requireLegacyConditions();
            return new ConditionView(source.subList(fromIndex, toIndex));
        }

        @Override
        public ListIterator<Pair<FieldKey, String>> listIterator(int index) {
            requireLegacyConditions();
            var iterator = source.listIterator(index);
            return new ListIterator<>() {
                @Override
                public boolean hasNext() {
                    requireLegacyConditions();
                    return iterator.hasNext();
                }

                @Override
                public Pair<FieldKey, String> next() {
                    requireLegacyConditions();
                    return copyCondition(iterator.next());
                }

                @Override
                public boolean hasPrevious() {
                    requireLegacyConditions();
                    return iterator.hasPrevious();
                }

                @Override
                public Pair<FieldKey, String> previous() {
                    requireLegacyConditions();
                    return copyCondition(iterator.previous());
                }

                @Override
                public int nextIndex() {
                    requireLegacyConditions();
                    return iterator.nextIndex();
                }

                @Override
                public int previousIndex() {
                    requireLegacyConditions();
                    return iterator.previousIndex();
                }

                @Override
                public void remove() {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void set(Pair<FieldKey, String> value) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void add(Pair<FieldKey, String> value) {
                    throw new UnsupportedOperationException();
                }
            };
        }
    }

    @Override
    protected String getKeyStr() {
        if (changed) {
            var re = new StringBuilder();
            re.append(scope).append("/");
            conditions.forEach(c -> {
                if (c.mode() != MatchMode.LEGACY) {
                    re.append(c.mode()).append(":");
                }
                re.append(c.field()).append("=").append(c.value()).append("/");
            });
            fields.forEach(f -> re.append(f).append("/"));
            strKey = re.toString();
            changed = false;
        }

        return strKey;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }

        if (!(obj instanceof RecordKey other)) {
            return false;
        }

        if (this.scope != other.scope) {
            return false;
        }

        if (this.fields.size() != other.fields.size()) {
            return false;
        }

        var conditionSize = this.conditions.size();
        if (conditionSize != other.conditions.size()) {
            return false;
        }

        for (var field : this.fields) {
            if (!other.fields.contains(field)) {
                return false;
            }
        }

        for (var i = 0; i < conditionSize; i++) {
            if (!this.conditions.get(i).equals(other.conditions.get(i))) {
                return false;
            }
        }

        return true;
    }
}
