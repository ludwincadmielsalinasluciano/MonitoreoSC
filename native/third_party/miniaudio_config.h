#pragma once

// Mismas opciones que miniaudio_impl.c: si difieren, las estructuras no coinciden entre unidades.
#define MA_NO_ENCODING
#define MA_NO_GENERATION
#define MA_NO_ENGINE
#define MA_NO_NODE_GRAPH
#define MA_NO_RESOURCE_MANAGER

#if defined(_WIN32)
#define MA_ENABLE_ONLY_SPECIFIC_BACKENDS
#define MA_ENABLE_WASAPI
#else
#define MA_NO_DEVICE_IO
#endif

#include "miniaudio.h"
