package app.tessilla.i18n;

import java.util.Locale;

/** Language of the texts. The names are saved in the settings: do not change them. */
public enum Language {
    /** Italian or English, as the system when Tessilla starts. English if it uses another language. */
    SYSTEM,
    ITALIAN,
    ENGLISH;

    /** Before {@link Texts#use} can change it. */
    private static final Locale SYSTEM_LOCALE = Locale.getDefault();

    /** The languages have their own names, so everyone can find theirs. */
    public String label() {
        return switch (this) {
            case SYSTEM -> Texts.tr("language.system");
            case ITALIAN -> "Italiano";
            case ENGLISH -> "English";
        };
    }

    Locale locale() {
        return switch (this) {
            case SYSTEM -> SYSTEM_LOCALE.getLanguage().equals("it") || SYSTEM_LOCALE.getLanguage().equals("en")
                    ? SYSTEM_LOCALE : Locale.ENGLISH;
            case ITALIAN -> Locale.ITALY;
            case ENGLISH -> SYSTEM_LOCALE.getLanguage().equals("en") ? SYSTEM_LOCALE : Locale.ENGLISH;
        };
    }
}
