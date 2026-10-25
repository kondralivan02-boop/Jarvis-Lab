package io.jarvis.mobile.openai
class Session { val subject="synthetic";val clientId="synthetic";val idToken="synthetic" }
class OpenAiAuthManager(c:android.content.Context) { fun existingSession()=if(android.content.TestPlatform.session) Session() else null }
