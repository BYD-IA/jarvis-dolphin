# Jarvis para BYD Dolphin GS

Assistente de voz que fica rodando em segundo plano na multimídia. Você diz **"Jarvis"** e ele atende.

## O que faz (versão 1)
- Escuta a palavra "Jarvis" sem internet (Vosk, modelo pequeno em português).
- Conversa por voz em tempo real com o Gemini (Live API).
- Modo tradução: "Jarvis, modo gringo" traduz a conversa com o passageiro nos dois sentidos.
- Conta os minutos de uso do mês ("Jarvis, quanto eu usei este mês?").
- Liga sozinho com a multimídia e procura atualização a cada 6 horas.

## Baixar
A versão mais nova fica sempre em:
https://github.com/BYD-IA/jarvis-dolphin/releases/latest/download/jarvis.apk

## Configurar sem novo APK
O arquivo `config/jarvis.json` muda a personalidade, o modelo, a voz, os tempos e as palavras de chamada.
O app baixa esse arquivo a cada conversa.

## Requisitos da multimídia
Android 10 (API 29), ARM64, targetSdk 33.
