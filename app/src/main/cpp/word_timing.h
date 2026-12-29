#pragma once
#include <stdint.h>
#include "whisper.h"

// Serializza il risultato di whisper_full in UTF-8, una riga per elemento:
//   "S\tinizioMs\tfineMs\ttesto\n"   segmento
//   "W\tinizioMs\tfineMs\tparola\n"  parola
// Gli inizi delle parole vengono dai timestamp DTW (se il contesto li calcola) e sono
// rifiniti sull'audio: una parola non parte mai dentro una pausa.
// Restituisce memoria da liberare con free(); NULL se non c'e' testo o memoria.
char *voce_serialize_result(struct whisper_context *ctx, const float *samples, int nSamples);
