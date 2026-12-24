# Hand gestures

`models/palm.onnx` and `models/hand.onnx` are the MediaPipe Hands networks as converted by the OpenCV model zoo. `apps/android/app/src/main/assets/hand/` holds the original files of the same networks for Android. The test pictures in `pictures/` come from the MediaPipe project. All of them are under the Apache License 2.0, see `models/LICENSE`.

The networks run on the device. Camera pictures are neither stored nor sent.
