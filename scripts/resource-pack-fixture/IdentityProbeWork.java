package io.github.wickidcow.validation;

/** One complete native assertion unit at a time; called only on the validated fixture owner. */
interface IdentityProbeWork {
    boolean hasNext();

    String stage();

    String itemId();

    void next(IdentityProbeTiming timing) throws Exception;
}
