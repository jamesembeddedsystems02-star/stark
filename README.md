# Stark

A personal assistant for Android that you can talk to or type to. It answers questions and does things on the phone. One switch changes between a cloud model and a model on your own PC.

## How it works

```
mic -> speech to text -> agent loop <-> model (cloud or local, streaming)
                             |
                             v
                         phone tools
                             |
speaker <- text to speech <- reply, spoken sentence by sentence
```

The model decides which tool to call, the app runs it, and the result goes back to the model until it can answer (six steps at most). Any server with an OpenAI-compatible `/chat/completions` endpoint works. There are no third-party libraries.

## Set up

**Default model:** Kimi K3.1 Pro, an open-weight mixture-of-experts model by Moonshot AI with 2.8 trillion parameters in total and about 104 billion active per token. It runs on Moonshot's servers; Stark connects to it and does not contain or train it. Get a key at platform.kimi.ai (paid). Stark asks it for low reasoning effort to keep replies quick.

**Cloud:** open Settings, pick a provider, paste its API key, tap *Choose from list*, pick a model that supports tool calling, and save.

**Local, with Ollama on a PC:**

1. Install Ollama and pull a model that supports tools.
2. Make it reachable on your network: set the environment variable `OLLAMA_HOST=0.0.0.0` and restart Ollama. Allow port 11434 on private networks only. Ollama has no password, so never expose the port to the internet.
3. In Settings, enter `http://<PC address>:11434/v1`, choose the model and save.
4. Tap the *Cloud* button on the main screen so it reads *Local*.

LM Studio works the same way, normally on port 1234.

## What it can do

| Runs straight away | Asks you first | Opens filled in, you finish it |
|---|---|---|
| Alarm, timer, open app, web search, Wikipedia, weather, battery, flashlight, volume, save and read notes, map | Open a web page, delete a note | Text message, phone call, calendar event |

Stark never sends a message or places a call by itself.

Spoken questions get spoken replies; typed ones stay silent. *Hands-free* listens again after each reply. There is no wake word.

## Privacy

- In Cloud mode, the conversation goes to the provider you chose (for Kimi, Moonshot AI, based in Beijing), including notes when the model reads them. In Local mode it goes to your PC.
- Flipping the switch starts a new chat, so a local conversation is not passed to the cloud.
- Speech is turned into text by the phone's speech service, often Google's, which may use the internet even in Local mode.
- Weather lookups go to Open-Meteo and fact lookups to Wikipedia.
- API keys are encrypted with the Android Keystore and saved per server. Plain `http` is refused outside private networks.

## Build

- **Android Studio:** open the folder and run.
- **GitHub:** every push runs the tests and uploads a debug APK under *Actions*. Each run signs with a new debug key, so uninstall the old app before installing a new one.
- **Without Gradle, on Ubuntu:** `tools/build_apk.sh` (requirements are listed in the file).

## Add a tool

1. Describe it in `core/ToolSpecs.java`.
2. Handle its name in `PhoneTools.dispatch`.

If it affects other people, costs money or can't be undone, call `confirm(...)` first or open the app for the user to finish.

## Before selling it

Open-Meteo's free service is for non-commercial use, so get a paid plan or remove the weather tool. Don't ship your own API key inside the app, because it can be extracted; use a server of your own instead.
