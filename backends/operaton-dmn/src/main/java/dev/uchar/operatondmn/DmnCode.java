package dev.uchar.operatondmn;

/** The register of what this backend does not lower. A number keeps its meaning; a code is never reused. */
public enum DmnCode {
    INFER_FROM_EMPTY(1, "a form in a document with inferFromEmpty: false"),
    OBJECT_CREATION(2, "a creation of objects of this form"),
    ALLOCATION(3, "an allocation of this form"),
    UNIQUENESS(4, "a uniqueness rule of this form"),
    FACT_CREATION(5, "a creation of facts of this form"),
    START_POINT(6, "a timeline with a determined start point"),
    RECURSIVE_GROUP(7, "a recursive rule group"),
    UNKNOWN_FIELD(8, "a field this backend does not read"),
    TARGET_FORM(9, "a rule target of this form"),
    VALIDITY_WINDOW(10, "a rule version with a validity window"),
    DIMENSION(11, "a member with dimensions"),
    DATATYPE(12, "a value of this datatype"),
    TIMELINE_GRID(13, "a timeline grid with a start point or a count"),
    RECIPROCAL_FACT_TYPE(14, "a reciprocal fact type"),
    // 15 was a role name that two fact types share, which plays now
    READ_BESIDE_SUBJECT(16, "a read of a type its subject is not known to have"),
    TEMPORAL_IN_SCALAR(17, "a time-dependent read in a value without time"),
    EXPRESSION(18, "an expression of this form"),
    CONDITION(19, "a condition of this form"),
    LITERAL(20, "a literal of this kind"),
    CONTEXT_VALUE(21, "a session value of this name"),
    OPERANDS(22, "an operation over these kinds of value"),
    POWER(23, "a power"),
    INCOMPATIBLE_UNITS(24, "units that do not convert"),
    CALENDAR_UNIT(25, "a duration in no calendar unit"),
    BUILTIN(26, "a function of this kind"),
    BINDER(27, "a binder used in this place"),
    FOLD(28, "a fold of this form"),
    TOTAL(29, "a total over time of this form"),
    WHOLE_PERIOD(30, "a condition over a whole period"),
    DIVISION_IN_CONDITION(31, "a division inside a condition of this form"),
    PREDICATE(32, "a predicate of this kind"),
    DEFAULTS(33, "a combination of defaults of this form"),
    ASSIGNMENT(34, "a value written to another kind of member"),
    CYCLE(35, "a member that depends on itself"),
    UNKNOWN_NAME(36, "a name the model does not declare"),
    DOCUMENT(37, "a document that is not uchar-ir-v1");

    private final int number;
    private final String sentence;

    DmnCode(int number, String sentence) {
        this.number = number;
        this.sentence = sentence;
    }

    public String id() { return String.format("DMN-%03d", number); }

    public String sentence() { return sentence; }

    Refusal refuse(String detail) { return new Refusal(this, detail); }
}
