package com.xzavier0722.mc.plugin.slimefun4.storage.common;

import static org.junit.jupiter.api.Assertions.*;

import io.github.bakedlibs.dough.collections.Pair;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class RecordKeyLiteralConditionTest {
    @Test
    void criteriaAreImmutableAndTheViewRetainsSupportedAdditionOrder() {
        var key = new RecordKey(DataScope.CHUNK_DATA);
        var view = key.getCriteria();
        assertFalse(key.hasConditions());
        assertFalse(key.hasLiteralConditions());
        assertTrue(view.isEmpty());

        key.addCondition(FieldKey.DATA_KEY, "legacy_%");
        key.addExactCondition(FieldKey.CHUNK, "world_%!;0:0");
        key.addPrefixCondition(FieldKey.DATA_VALUE, "prefix_%;");

        assertTrue(key.hasConditions());
        assertTrue(key.hasLiteralConditions());
        assertEquals(
                List.of(
                        new RecordKey.Criterion(FieldKey.DATA_KEY, "legacy_%", RecordKey.MatchMode.LEGACY),
                        new RecordKey.Criterion(FieldKey.CHUNK, "world_%!;0:0", RecordKey.MatchMode.EXACT),
                        new RecordKey.Criterion(FieldKey.DATA_VALUE, "prefix_%;", RecordKey.MatchMode.PREFIX)),
                view);
        assertThrows(UnsupportedOperationException.class, view::clear);
        assertThrows(UnsupportedOperationException.class, () -> view.set(0, view.get(1)));
        assertThrows(UnsupportedOperationException.class, () -> view.add(view.getFirst()));
        var iterator = view.iterator();
        iterator.next();
        assertThrows(UnsupportedOperationException.class, iterator::remove);
    }

    @Test
    void legacyConstructorsAndMethodsRetainTextHashAndDetachedPairs() {
        var supplied = new Pair<>(FieldKey.CHUNK, "world_%;0:0");
        var key = new RecordKey(DataScope.CHUNK_DATA, Set.of(FieldKey.CHUNK), List.of(supplied));
        var view = key.getConditions();
        var criteria = key.getCriteria();
        String original = "CHUNK_DATA/CHUNK=world_%;0:0/CHUNK/";
        assertEquals(original, key.toString());
        assertEquals(original.hashCode(), key.hashCode());

        supplied.setSecondValue("changed-input");
        view.getFirst().setSecondValue("changed-export");
        assertEquals("world_%;0:0", criteria.getFirst().value());
        assertEquals(RecordKey.MatchMode.LEGACY, criteria.getFirst().mode());
        assertEquals(List.of(new Pair<>(FieldKey.CHUNK, "world_%;0:0")), view);
        assertFalse(key.hasLiteralConditions());

        key.addCondition(FieldKey.DATA_KEY, true);
        assertEquals(2, view.size());
        assertEquals(new Pair<>(FieldKey.DATA_KEY, "1"), view.getLast());
        var equivalent = new RecordKey(
                DataScope.CHUNK_DATA,
                Set.of(FieldKey.CHUNK),
                List.of(new Pair<>(FieldKey.CHUNK, "world_%;0:0"), new Pair<>(FieldKey.DATA_KEY, "1")));
        assertEquals(equivalent, key);
        assertEquals(equivalent.hashCode(), key.hashCode());
    }

    @Test
    void legacyNullEntriesAndValuesRemainReadableWithoutNewValidation() {
        var key = new RecordKey(
                DataScope.CHUNK_DATA,
                Set.of(),
                Arrays.asList(null, new Pair<>(FieldKey.CHUNK, null), new Pair<>(null, "value")));
        assertNull(key.getConditions().getFirst());
        assertNull(key.getCriteria().getFirst());
        assertNull(key.getConditions().get(1).getSecondValue());
        assertNull(key.getCriteria().get(1).value());
        assertNull(key.getConditions().get(2).getFirstValue());
        assertNull(key.getCriteria().get(2).field());
        key.addCondition(null, (String) null);
        assertEquals(new Pair<>(null, null), key.getConditions().getLast());
        assertFalse(key.hasLiteralConditions());
    }

    @ParameterizedTest
    @EnumSource(
            value = RecordKey.MatchMode.class,
            names = {"EXACT", "PREFIX"})
    void literalConditionsCannotBeReadThroughAnUnawareLegacyAdapter(RecordKey.MatchMode mode) {
        var key = new RecordKey(DataScope.CHUNK_DATA);
        addLiteral(key, mode, FieldKey.CHUNK, "world_%;");
        assertThrows(IllegalStateException.class, key::getConditions);
        assertEquals(mode, key.getCriteria().getFirst().mode());
    }

    @ParameterizedTest
    @EnumSource(
            value = RecordKey.MatchMode.class,
            names = {"EXACT", "PREFIX"})
    void capturedLegacyViewsAndIteratorsAlsoRefuseAfterLiteralAppend(RecordKey.MatchMode mode) {
        var key = new RecordKey(DataScope.CHUNK_DATA);
        key.addCondition(FieldKey.DATA_KEY, "legacy");
        var root = key.getConditions();
        var subview = root.subList(0, 1);
        var reverse = root.reversed();
        var iterator = root.listIterator();
        var subIterator = subview.listIterator();

        addLiteral(key, mode, FieldKey.CHUNK, "world_%;");

        assertThrows(IllegalStateException.class, root::size);
        assertThrows(IllegalStateException.class, () -> root.get(0));
        assertThrows(IllegalStateException.class, root::toArray);
        assertThrows(IllegalStateException.class, subview::size);
        assertThrows(IllegalStateException.class, () -> subview.get(0));
        assertThrows(IllegalStateException.class, reverse::getFirst);
        assertThrows(IllegalStateException.class, iterator::hasNext);
        assertThrows(IllegalStateException.class, iterator::next);
        assertThrows(IllegalStateException.class, subIterator::next);
    }

    @ParameterizedTest
    @EnumSource(
            value = RecordKey.MatchMode.class,
            names = {"EXACT", "PREFIX"})
    void nullLiteralArgumentsAreRejectedBeforeChangingTheKey(RecordKey.MatchMode mode) {
        var key = new RecordKey(DataScope.CHUNK_DATA);
        var text = key.toString();
        int hash = key.hashCode();
        assertThrows(NullPointerException.class, () -> addLiteral(key, mode, null, "value"));
        assertThrows(NullPointerException.class, () -> addLiteral(key, mode, FieldKey.CHUNK, null));
        assertFalse(key.hasConditions());
        assertFalse(key.hasLiteralConditions());
        assertTrue(key.getConditions().isEmpty());
        assertEquals(text, key.toString());
        assertEquals(hash, key.hashCode());
    }

    @Test
    void matchModeParticipatesInKeyIdentityAndInvalidatesCachedText() {
        var legacy = new RecordKey(DataScope.CHUNK_DATA);
        var exact = new RecordKey(DataScope.CHUNK_DATA);
        var prefix = new RecordKey(DataScope.CHUNK_DATA);
        var equivalent = new RecordKey(DataScope.CHUNK_DATA);
        var emptyText = exact.toString();
        exact.hashCode();

        legacy.addCondition(FieldKey.CHUNK, "world;");
        exact.addExactCondition(FieldKey.CHUNK, "world;");
        prefix.addPrefixCondition(FieldKey.CHUNK, "world;");
        equivalent.addExactCondition(FieldKey.CHUNK, "world;");

        assertNotEquals(emptyText, exact.toString());
        assertNotEquals(legacy, exact);
        assertNotEquals(legacy, prefix);
        assertNotEquals(exact, prefix);
        assertNotEquals(legacy.toString(), exact.toString());
        assertNotEquals(exact.toString(), prefix.toString());
        assertEquals(equivalent, exact);
        assertEquals(equivalent.hashCode(), exact.hashCode());
    }

    private static void addLiteral(RecordKey key, RecordKey.MatchMode mode, FieldKey field, String value) {
        switch (mode) {
            case EXACT -> key.addExactCondition(field, value);
            case PREFIX -> key.addPrefixCondition(field, value);
            case LEGACY -> throw new IllegalArgumentException("Expected a literal mode");
        }
    }
}
