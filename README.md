# Protokolant

Aplikacja na Androida, która nagrywa spotkanie i **w całości na telefonie, bez internetu** robi z niego:

- **transkrypcję** (Whisper large-v3-turbo przez [whisper.cpp](https://github.com/ggml-org/whisper.cpp)),
- **notatkę**: wierne uporządkowanie wszystkiego, co padło (wątki, ustalenia, zadania: kto, co, do kiedy), napisane przez polski model **Bielik 4.5B v3.0** ([SpeakLeash](https://speakleash.org/)) przez [llama.cpp](https://github.com/ggml-org/llama.cpp).

Internet jest potrzebny tylko raz, do pobrania modeli (ok. 6 GB). Nagrania, transkrypcje i notatki nie opuszczają telefonu.

## Instalacja

Najnowsze APK: zakładka **Releases** → *Protokolant na Androida (najnowsza wersja)* → `Protokolant.apk`. Każdy push do `main` buduje nową wersję (GitHub Actions); kolejne wersje instalują się na poprzednie.

## Jak to działa

1. **Nagrywanie**: WAV 16 kHz mono, w tle (można zgasić ekran), z pauzą.
2. **Transkrypcja** w tle (usługa pierwszoplanowa z powiadomieniem): nagranie dzielone na kawałki ok. 10 min w najcichszych miejscach, wykrywanie mowy (Silero VAD), wyszukiwanie wiązkowe (beam 5), filtr typowych „halucynacji” Whispera. Postęp jest zapisywany po każdym kawałku, więc po przerwie praca wznawia się od miejsca, w którym stanęła.
3. **Notatka**: transkrypcja dzielona na fragmenty mieszczące się w kontekście modelu, każdy fragment porządkowany osobno z poleceniem „nie streszczaj, niczego nie pomijaj, niczego nie dodawaj”. Wątki z kolejnych fragmentów są łączone, ustalenia i zadania zbierane na końcu. Gdy model zawiedzie na fragmencie, do notatki trafia surowy fragment transkrypcji, żeby nic nie zginęło.
4. **Sprawdzenie i akceptacja**: transkrypcję i notatkę można poprawić ręcznie. Po akceptacji aplikacja proponuje usunięcie nagrania dźwiękowego.
5. **Eksport**: PDF, Word (DOCX) albo TXT, z pełną transkrypcją lub bez; zapis w telefonie albo wysyłka e-mailem.
6. **Blokada** odciskiem palca (lub kodem ekranu blokady).

## Modele

| Model | Plik | Rozmiar | Źródło |
|---|---|---|---|
| Whisper large-v3-turbo (domyślny) | `ggml-large-v3-turbo-q8_0.bin` | 834 MB | huggingface.co/ggerganov/whisper.cpp |
| Whisper large-v3 (opcja, wolniejszy) | `ggml-large-v3-q5_0.bin` | 1,1 GB | huggingface.co/ggerganov/whisper.cpp |
| Silero VAD | `ggml-silero-v6.2.0.bin` | 1 MB | huggingface.co/ggml-org/whisper-vad |
| Bielik 4.5B v3.0 Instruct Q8_0 | GGUF | 5,1 GB | rejestr Ollama `speakleash/bielik-4.5b-v3.0-instruct:Q8_0` (publiczny), zapasowo Hugging Face |

Pliki są weryfikowane sumami kontrolnymi (SHA-1 dla Whispera, SHA-256 z manifestu dla Bielika). Każdy model można też wskazać z pamięci telefonu („Wskaż plik”).

## Budowanie

```
git clone --recurse-submodules https://github.com/DrPatroleum/protokolant
cd protokolant/android
./gradlew :app:assembleRelease
```

Wymaga Android SDK z NDK (Gradle doinstaluje NDK i CMake). Biblioteki natywne: `whisper.cpp` v1.9.6 i `llama.cpp` b13044 jako podmoduły w `third_party/`, każda zlinkowana statycznie z własną kopią ggml w osobnej bibliotece `.so` (symbole ukryte, więc się nie gryzą). Kod jest kompilowany pod ARMv8.2+ z dotprod/fp16/i8mm (telefony z ostatnich lat).

## Licencje

Kod aplikacji: MIT. whisper.cpp, llama.cpp: MIT. Whisper: MIT. Bielik: Apache 2.0.
