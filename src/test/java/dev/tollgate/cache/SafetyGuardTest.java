package dev.tollgate.cache;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;

import static org.assertj.core.api.Assertions.assertThat;

class SafetyGuardTest {

    private final SafetyGuard guard = new SafetyGuard(EnumSet.allOf(GuardCheck.class));

    @Test
    void differentNumbersOrIdsAreRefused() {
        assertThat(guard.differences("Refund order 4812", "Refund order 4813")).containsExactly(GuardCheck.NUMBERS);
        assertThat(guard.differences("Track AWB123456", "Track AWB123465")).contains(GuardCheck.NUMBERS);
        assertThat(guard.differences("Meeting at 10:30", "Meeting at 11:30")).contains(GuardCheck.NUMBERS);
        assertThat(guard.differences("Table for two", "Table for three")).contains(GuardCheck.NUMBERS);
    }

    @Test
    void sameNumbersWrittenDifferentlyAreAllowed() {
        assertThat(guard.differences("Convert 1,000 USD", "Convert 1000 USD")).isEmpty();
        assertThat(guard.differences("What is 15% of 200?", "Calculate 15 percent of 200")).isEmpty();
    }

    @Test
    void differentEmailsOrUrlsAreRefused() {
        assertThat(guard.differences("Email anita@example.com", "Email anil@example.com"))
                .contains(GuardCheck.CONTACTS);
        assertThat(guard.differences("Is https://example.com safe?", "Is https://example.org safe?"))
                .contains(GuardCheck.CONTACTS);
    }

    @Test
    void differentQuotedTextIsRefused() {
        assertThat(guard.differences("Translate \"good morning\" to Hindi", "Translate \"good night\" to Hindi"))
                .contains(GuardCheck.QUOTES);
    }

    @Test
    void negationOnOneSideOnlyIsRefused() {
        assertThat(guard.differences("Show orders that were delivered", "Show orders that were not delivered"))
                .containsExactly(GuardCheck.NEGATION);
        assertThat(guard.differences("Can I pay by card?", "Why can't I pay by card?"))
                .contains(GuardCheck.NEGATION);
        assertThat(guard.differences("Take it with food?", "Take it without food?"))
                .contains(GuardCheck.NEGATION);
    }

    @Test
    void negationOnBothSidesIsAllowed() {
        assertThat(guard.differences("Orders that were not delivered", "Orders that haven't been delivered"))
                .isEmpty();
    }

    @Test
    void differentNamesAreRefused() {
        assertThat(guard.differences("Cheapest flight to Paris", "Cheapest flight to London"))
                .containsExactly(GuardCheck.NAMES);
    }

    @Test
    void sameNamesInADifferentOrderAreAllowed() {
        assertThat(guard.differences("Who is the CEO of Google?", "Who runs Google as CEO?")).isEmpty();
        assertThat(guard.differences("Summarise the Q3 report for Acme", "Give me a summary of Acme's Q3 report"))
                .isEmpty();
    }

    @Test
    void aNameWrittenInDifferentCaseOrAtTheStartIsStillTheSameName() {
        assertThat(guard.differences("How do I prepare for UPSC exams?", "how to prepare for upsc")).isEmpty();
        assertThat(guard.differences("Compare PostgreSQL and MySQL", "PostgreSQL vs MySQL")).isEmpty();
    }

    @Test
    void aNameMissingFromTheOtherQuestionIsRefused() {
        assertThat(guard.differences("How do I install Docker on Ubuntu?", "How do I install Docker?"))
                .containsExactly(GuardCheck.NAMES);
    }

    @Test
    void aParaphraseWithNoDetailsIsAllowed() {
        assertThat(guard.differences("How do I reset my password?", "I forgot my password, how can I reset it?"))
                .isEmpty();
    }

    @Test
    void checksThatAreTurnedOffAreIgnored() {
        SafetyGuard numbersOnly = new SafetyGuard(EnumSet.of(GuardCheck.NUMBERS));
        assertThat(numbersOnly.differences("Flight to Paris", "Flight to London")).isEmpty();
    }
}
