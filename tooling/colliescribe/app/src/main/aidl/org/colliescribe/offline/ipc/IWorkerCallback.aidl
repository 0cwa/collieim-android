package org.colliescribe.offline.ipc;

oneway interface IWorkerCallback {
  void onStarted();
  void onResult(String text);
  void onError();
}
