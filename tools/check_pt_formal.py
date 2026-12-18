#!/usr/bin/env python3
"""CI check: res/values-pt must address the user as "você" (formal), never "tu".

Two rule classes:

1. ALWAYS INFORMAL — unambiguous second-person "tu" forms. Zero exceptions:
   possessives (teu/tua/…), object pronouns (te, contigo), present-tense
   tu-conjugations (queres, podes, tens, …) and tu infinitivo flexionado
   (quiseres, desativares, …).

2. IMPERATIVE-TU CANDIDATES — verb forms that are informal imperatives when
   used as commands ("Escolhe", "Carrega", "Permite") but are also legitimate
   3rd-person present indicative ("a app procura"), nouns ("marca") or
   adjectives ("ativa"). These fail the build UNLESS the (string key, form)
   pair is listed in EXCEPTIONS below with a documented justification.

Exit code 1 with a report when anything fails; 0 when clean.
"""

import re
import sys
from pathlib import Path

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent
PT_STRINGS = ROOT / "res" / "values-pt" / "strings.xml"

ALWAYS_INFORMAL = [
    # possessives / pronouns
    "teu", "tua", "teus", "tuas", "contigo", "tu", "te", "ti",
    # present tense, 2nd person singular (tu)
    "queres", "podes", "tens", "estás", "fazes", "consegues", "sabes",
    "dizes", "pões", "vais", "vês", "andas", "ouves", "sais", "vens", "dás", "lês",
    # infinitivo flexionado / futuro do subjuntivo forms of "tu"
    "quiseres", "usares", "desativares", "ativares", "terminares", "vires",
    "fizeres", "puderes", "tiveres", "estiveres", "disseres", "conseguires",
    "abrires", "fechares", "escolheres", "carregares", "permitires", "leres",
    "seguires", "removeres", "mudares", "entrares", "passares", "continuares",
    "veres", "deres", "saíres", "instalares", "atualizares", "clicares",
]

# Imperative-tu candidates: informal as commands, but legitimate in other uses.
IMPERATIVE_CANDIDATES = [
    "escolhe", "carrega", "toca", "prime", "abre", "liga", "desliga", "confirma",
    "introduz", "seleciona", "ativa", "desativa", "arrasta", "usa", "clica",
    "mantém", "adiciona", "verifica", "garante", "evita", "fecha", "instala",
    "atualiza", "experimenta", "volta", "continua", "insere", "escreve", "marca",
    "move", "copia", "apaga", "elimina", "guarda", "procura", "espera", "tenta",
    "começa", "inicia", "reinicia", "desliza", "larga", "pressiona", "segura",
    "navega", "personaliza", "configura", "ajusta", "aumenta", "diminui",
    "restaura", "repõe", "limpa", "esvazia", "completa", "finaliza", "termina",
    "aceita", "rejeita", "ignora", "permite", "bloqueia", "desbloqueia",
    "oculta", "mostra", "esconde", "cria", "acede", "muda", "remove", "define",
    "sai", "lê", "segue", "faz", "vai", "avança", "transfere", "emparelha",
]

# Documented exceptions (string key -> allowed forms). Justifications:
# "3rd person" = present indicative describing what a feature or the app does,
# not a command to the user; "noun" = the word is a noun in context;
# "adjective" = participle/adjective agreeing with a noun.
EXCEPTIONS = {
    # --- 3rd-person present indicative (feature descriptions) ---
    "power_service_desc": {"permite"},                        # "Permite que a TV Bela remapeie…" — describes the service
    "text_adds_a_presentation_card_to_home": {"adiciona"},    # "Adds a card" — feature description
    "text_automatically_follows_your_weather_locat": {"segue"},
    "text_caffeine_enabled_tv_will_stay_awake_and": {"bloqueia"},
    "text_checks_github_releases_techgenius1_tvos": {"procura", "instala"},
    "text_each_person_keeps_their_own_keep_watchin": {"mantém"},
    "text_each_tv_brand_uses_different_package_and": {"usa", "marca"},
    "text_grants_write_secure_settings_closes_port": {"fecha"},
    "text_grants_write_secure_settings_once_to_sel": {"fecha"},  # "[a app] fecha a ligação" — 3rd person present
    "setup_adb_close_steps": {"fecha"},                          # "a porta de depuração fecha automaticamente" — 3rd person present
    "text_home_button_fix_enabled_pressing_home_wi": {"abre"},
    "text_on_pressing_home_launches_tvos_launcher": {"abre"},
    "text_the_home_button_opens_tvos_launcher": {"abre"},
    "text_keeps_network_adb_enabled_for_cleanyourt": {"mantém"},
    "text_uses_local_adb_to_grant_permissions_and": {"usa", "mantém"},
    "text_your_name_and_an_avatar_each_profile_kee": {"mantém"},
    "text_wallpaper_quality_hint": {"mantém", "completa"},  # completa = adjective (resolução nativa completa)
    "text_long_press_volume_fix_enabled_for_tvs_wh": {"repete"},
    "text_this_resets_look_scenes_clock_and_langua": {"repõe"},
    "text_adb_is_active_selecting_install_will_dow": {"vai"},
    "text_adb_is_turned_off_secure_mode_selecting": {"vai"},
    "text_please_download_cleanyourtv_first_it_wil": {"vai"},
    "text_secure_mode_selected_adb_will_grant_writ": {"vai"},
    "text_this_will_disable_keep_alive_and_remove": {"vai"},
    "text_play_as_soon_as_the_tv_turns_on_signage": {"liga"},   # "assim que a TV liga" — the TV turns on
    "message_sleep_off_in_minutes": {"desliga"},                # the TV turns off in X min
    "presentation_web_the_page_opens_full_screen_on_the_tv_and_scro_cd0e902c": {"abre"},
    "adb_wifi_instructions": {"abre", "lê", "emparelha"},       # "the overlay opens…", "TV Bela reads…"
    "adb_wifi_banner_handsfree_ready": {"lê"},
    "adb_wifi_banner_overlay_ready": {"mostra"},
    "adb_wifi_overlay_perm_msg": {"fecha", "sai", "lê", "mostra"},
    "message_security_warning_keep_alive_monitors_and_restore": {"restaura"},  # Keep Alive restores — 3rd person
    # --- nouns ---
    "cyt_brand_oem": {"marca"},                                 # brand/OEM label
    "text_quick_brand_filters": {"marca"},
    "text_search_filter_by_brand_or_model": {"marca"},
    "text_search_tv_model_or_brand": {"marca"},
    "text_pull_full_app_list_from_adb_and_match_mo_795599": {"completa", "marca"},
    "text_waiting_for_approval": {"espera"},                    # "à espera de" — noun
    "presentation_invalid_wait": {"espera"},                    # "tempo de espera" — noun
    # --- adjectives / participles ---
    "text_enabled": {"ativa"},
    "text_one_scene_has_to_stay_on": {"ativa"},
    "adb_status_wifi_paired_on": {"ativa"},
    "adb_wifi_connect_port_found": {"ativa"},
    "adb_wifi_toast_paired_keep_on": {"ativa"},
    "text_mode_secure_auto_setup_close_adb_recomme": {"segura"},  # "configuração segura"
    "text_secure_setup_adb": {"segura"},
    "text_switch_between_secure_auto_setup_persist": {"segura"},
    "text_no_hidden_apps_hold_ok_on_any_app_on_the": {"oculta"},
    "settings_notif_hidden_apps_count": {"oculta"},
    "settings_notif_status_hidden": {"oculta"},
    "text_pull_full_app_list_from_adb_and_match_mo_17de20": {"completa"},
    "text_pulling_full_package_list_from_adb_and_c": {"completa"},
    "text_view_or_filter_the_complete_list_of_supp": {"completa"},
    "search_open_full_search_in_app": {"completa"},
}

ALWAYS_RE = re.compile(r"\b(" + "|".join(ALWAYS_INFORMAL) + r")\b", re.IGNORECASE)
CANDIDATE_RE = re.compile(r"\b(" + "|".join(IMPERATIVE_CANDIDATES) + r")\b", re.IGNORECASE)


def main():
    failures = []
    xml = PT_STRINGS.read_text(encoding="utf-8")
    for m in re.finditer(r'<string name="([^"]+)"[^>]*>(.*?)</string>', xml, re.S):
        key, value = m.group(1), m.group(2)
        for hit in ALWAYS_RE.finditer(value):
            failures.append("ALWAYS-INFORMAL '%s' in %s" % (hit.group(0), key))
        for hit in CANDIDATE_RE.finditer(value):
            form = hit.group(0).lower()
            if form in EXCEPTIONS.get(key, set()):
                continue
            failures.append("IMPERATIVE-TU? '%s' in %s: %r" % (hit.group(0), key, value[:90]))
    for m in re.finditer(r'<plurals name="([^"]+)"[^>]*>(.*?)</plurals>', xml, re.S):
        key, body = m.group(1), m.group(2)
        for hit in ALWAYS_RE.finditer(body):
            failures.append("ALWAYS-INFORMAL '%s' in plurals:%s" % (hit.group(0), key))
    if failures:
        print("pt-PT informal 'tu' forms found (use você / imperative formal):")
        for f in failures:
            print("  -", f)
        print()
        print("If a flagged form is legitimate 3rd-person present, a noun or an")
        print("adjective, document it in EXCEPTIONS in tools/check_pt_formal.py.")
        return 1
    print("pt-PT formal-você check passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
