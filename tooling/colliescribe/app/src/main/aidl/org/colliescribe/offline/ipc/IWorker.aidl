package org.colliescribe.offline.ipc;

import android.os.ParcelFileDescriptor;
import android.os.SharedMemory;
import org.colliescribe.offline.ipc.IWorkerCallback;

interface IWorker {
  int workerUid();
  void transcribe(in SharedMemory audio, in ParcelFileDescriptor asr, in ParcelFileDescriptor vad, IWorkerCallback callback);
  void cancel();
}
